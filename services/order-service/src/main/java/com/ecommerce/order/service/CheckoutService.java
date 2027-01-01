package com.ecommerce.order.service;

import com.ecommerce.common.web.ApiError.FieldViolation;
import com.ecommerce.order.api.dto.OrderResponse;
import com.ecommerce.order.domain.OrderStatus;
import com.ecommerce.order.domain.ShippingAddress;
import com.ecommerce.order.gateway.CartClient;
import com.ecommerce.order.gateway.CartValidation;
import com.ecommerce.order.gateway.CartValidation.Cart;
import com.ecommerce.order.gateway.CartValidation.Issue;
import com.ecommerce.order.gateway.CartValidation.Line;
import com.ecommerce.order.gateway.CustomerClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Checkout, seen from outside the transaction: may this cart become an order, and what happens
 * once it has.
 *
 * <p><strong>Not transactional, and a separate bean from {@link OrderPlacement}, which
 * is.</strong> The cart may only be emptied after the order has been committed. In one method
 * it would be emptied before, and in one class the call to a {@code @Transactional} method
 * would bypass Spring's proxy and run without a transaction at all.
 */
@Service
public class CheckoutService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);

    /** The width of {@code orders.customer_email}. */
    static final int MAX_EMAIL_LENGTH = 320;

    /**
     * inventory-service's limit for one reservation. A cart can exceed it, because adding a
     * product again adds to its quantity.
     */
    static final int MAX_QUANTITY_PER_LINE = 999;

    /** payment-service's limit. The catalog allows a price of zero, or of half a cent. */
    static final BigDecimal MIN_TOTAL = new BigDecimal("0.01");

    private final CartClient carts;
    private final CustomerClient customers;
    private final OrderPlacement placement;

    public CheckoutService(CartClient carts, CustomerClient customers, OrderPlacement placement) {
        this.carts = carts;
        this.customers = customers;
        this.placement = placement;
    }

    /**
     * Turns the shopper's cart into an order, {@code CONFIRMED} or {@code CANCELLED}.
     *
     * <p>Everything that can be refused is refused before the order exists. The limits of
     * inventory and payment are checked here too: finding out from their {@code 400} would
     * leave the stock already reserved held, with no order and no service at fault.
     *
     * @throws CheckoutRefusedException if the cart cannot be ordered; nothing has happened
     */
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderResponse checkout(Shopper shopper, UUID addressId) {
        requireEmail(shopper.email());
        Cart cart = requireOrderable(carts.validate(shopper.token()));
        ShippingAddress address = customers.findAddress(shopper.token(), addressId)
                .orElseThrow(() -> new CheckoutRefusedException("The shipping address was not found"));
        requireChargeable(cart);

        OrderResponse order = placement.place(shopper, cart, address);

        // A cancelled order leaves the cart alone, so the shopper can change it and try again.
        if (order.status() == OrderStatus.CONFIRMED) {
            emptyCart(shopper, order.id());
        }
        return order;
    }

    private static void requireEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new CheckoutRefusedException("Your account has no email address");
        }
        if (email.length() > MAX_EMAIL_LENGTH) {
            throw new CheckoutRefusedException("Your account's email address is too long");
        }
    }

    private static Cart requireOrderable(CartValidation validation) {
        List<Line> lines = validation.cart().items();
        if (lines.isEmpty()) {
            throw new CheckoutRefusedException("The cart is empty");
        }
        if (!validation.valid()) {
            throw new CheckoutRefusedException(
                    "The cart has changed; check it and order again",
                    validation.issues().stream()
                            .map(issue -> new FieldViolation(issue.productId(), describe(issue)))
                            .toList());
        }
        List<FieldViolation> tooMany = lines.stream()
                .filter(line -> line.quantity() > MAX_QUANTITY_PER_LINE)
                .map(line -> new FieldViolation(line.productId(),
                        "No more than %d of %s can be ordered at once"
                                .formatted(MAX_QUANTITY_PER_LINE, line.productName())))
                .toList();
        if (!tooMany.isEmpty()) {
            throw new CheckoutRefusedException("The cart has too many of a product", tooMany);
        }
        return validation.cart();
    }

    private static String describe(Issue issue) {
        return switch (issue.type()) {
            case PRICE_CHANGED -> "The price of %s changed from %s to %s".formatted(
                    issue.productName(), display(issue.oldPrice()), display(issue.newPrice()));
            case UNAVAILABLE -> issue.productName() + " is no longer available";
        };
    }

    /** At least two decimals, and never rounded: two prices could otherwise look the same. */
    static String display(BigDecimal price) {
        BigDecimal shortest = price.stripTrailingZeros();
        return (shortest.scale() < 2 ? shortest.setScale(2) : shortest).toPlainString();
    }

    private static void requireChargeable(Cart cart) {
        BigDecimal total = cart.items().stream()
                .map(line -> line.unitPrice().multiply(BigDecimal.valueOf(line.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(MIN_TOTAL) < 0) {
            throw new CheckoutRefusedException("The order total must be at least " + MIN_TOTAL);
        }
    }

    /**
     * Whatever goes wrong here, the order is committed and paid for. Failing the request would
     * tell the customer otherwise, and they would order again.
     */
    private void emptyCart(Shopper shopper, UUID orderId) {
        try {
            carts.clear(shopper.token());
        } catch (RuntimeException e) {
            log.warn("Order {} is confirmed but its cart was not emptied: {}", orderId, e.getMessage());
        }
    }
}
