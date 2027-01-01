package com.ecommerce.order.service;

import com.ecommerce.order.api.dto.OrderResponse;
import com.ecommerce.order.domain.Order;
import com.ecommerce.order.domain.OrderEventType;
import com.ecommerce.order.domain.OrderItem;
import com.ecommerce.order.domain.OrderStatus;
import com.ecommerce.order.domain.ShippingAddress;
import com.ecommerce.order.gateway.AuthorizationResult;
import com.ecommerce.order.gateway.CartValidation.Cart;
import com.ecommerce.order.gateway.InventoryClient;
import com.ecommerce.order.gateway.PaymentClient;
import com.ecommerce.order.gateway.ReservationResult;
import com.ecommerce.order.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Saves an order, reserves its stock and takes its money, in <strong>one database transaction
 * around remote calls</strong>. That is normally a mistake, and here it is the point.
 *
 * <p>A transaction can only undo what is in its own database. When a service does not answer,
 * the order rolls back while the stock stays reserved, and after a commit it is worse: the
 * stock is sold, the money may be taken, and no order says so. The transaction also holds one
 * of five pooled connections for the whole checkout, so a slow payment-service blocks even
 * reading orders. Phase 3 replaces this with an outbox and a saga, and is measured against it.
 *
 * <p><strong>So do not repair it here.</strong> No retries, no cleanup after a failed call, and
 * no catching of the gateway's exceptions: they have to leave {@link #place} for the order to
 * roll back. Stock is released only when somebody clearly said no.
 */
@Component
class OrderPlacement {

    private static final Logger log = LoggerFactory.getLogger(OrderPlacement.class);

    private final OrderRepository orders;
    private final InventoryClient inventory;
    private final PaymentClient payments;

    OrderPlacement(OrderRepository orders, InventoryClient inventory, PaymentClient payments) {
        this.orders = orders;
        this.inventory = inventory;
        this.payments = payments;
    }

    /**
     * Returns the order as {@code CONFIRMED}, or as {@code CANCELLED} if inventory or the
     * payment was refused.
     *
     * <p>The response is built in here, while the transaction that loaded the order is open.
     */
    @Transactional
    public OrderResponse place(Shopper shopper, Cart cart, ShippingAddress address) {
        // Inserted now, not at commit: a row the database refuses must fail before any stock
        // is reserved for it. The later status changes do wait for the commit.
        Order order = orders.saveAndFlush(newOrder(shopper, cart, address));

        List<UUID> held = new ArrayList<>();
        for (OrderItem line : order.getItems()) {
            switch (inventory.reserve(order.getPublicId(), line.getSku(), line.getQuantity())) {
                case ReservationResult.Reserved reserved -> held.add(reserved.reservationId());
                case ReservationResult.Refused refused -> {
                    // Inventory's words count other people's stock, so they stay in the log.
                    log.info("Order {} cancelled, inventory refused {} x {}: {}", order.getPublicId(),
                            line.getQuantity(), line.getSku(), refused.reason());
                    return cancel(order, held, OrderEventType.STOCK_REJECTED,
                            "Not enough stock for " + line.getProductName());
                }
            }
        }
        order.transitionTo(OrderStatus.STOCK_RESERVED, OrderEventType.STOCK_RESERVED, null);

        return switch (payments.authorize(order.getPublicId(), order.getCustomerId(),
                order.getTotal(), order.getCurrency())) {
            case AuthorizationResult.Declined declined -> {
                log.info("Order {} cancelled: {}", order.getPublicId(), declined.reason());
                yield cancel(order, held, OrderEventType.PAYMENT_FAILED, declined.reason());
            }
            case AuthorizationResult.Authorized authorized ->
                    confirm(order, held, authorized.paymentId());
        };
    }

    /** Shipping and tax are zero: their rules would teach nothing about distributed systems. */
    private static Order newOrder(Shopper shopper, Cart cart, ShippingAddress address) {
        List<OrderItem> lines = cart.items().stream()
                .map(line -> new OrderItem(line.productId(), line.sku(), line.productName(),
                        line.unitPrice(), line.quantity()))
                .toList();
        return new Order(shopper.customerId(), shopper.email(), cart.currency(), address, lines,
                BigDecimal.ZERO, BigDecimal.ZERO);
    }

    /**
     * Stock first, then the money. Until the capture, the hold on the customer's card could
     * still be let go; a captured payment would need a refund, which nothing here can make.
     */
    private OrderResponse confirm(Order order, List<UUID> held, UUID paymentId) {
        order.transitionTo(OrderStatus.PAID, OrderEventType.PAYMENT_AUTHORIZED, null);
        held.forEach(inventory::commit);
        payments.capture(paymentId);
        order.transitionTo(OrderStatus.CONFIRMED, OrderEventType.RESERVATION_COMMITTED, null);
        return OrderResponse.from(order);
    }

    /** Stops at the first release that fails, like every other step. */
    private OrderResponse cancel(Order order, List<UUID> held, OrderEventType why, String reason) {
        held.forEach(inventory::release);
        order.transitionTo(OrderStatus.CANCELLED, why, reason);
        return OrderResponse.from(order);
    }
}
