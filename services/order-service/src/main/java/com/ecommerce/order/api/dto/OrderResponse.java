package com.ecommerce.order.api.dto;

import com.ecommerce.order.domain.Order;
import com.ecommerce.order.domain.OrderEvent;
import com.ecommerce.order.domain.OrderEventType;
import com.ecommerce.order.domain.OrderItem;
import com.ecommerce.order.domain.OrderStatus;
import com.ecommerce.order.domain.ShippingAddress;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An order as the API shows it, both when it is placed and when it is read back.
 *
 * <p>Clients must read {@code status}. A {@code 202} does not mean the order succeeded: a
 * declined payment is a {@code 202} with a {@code CANCELLED} order.
 *
 * @param reason   why the order was cancelled, or null if it was not
 * @param timeline every status the order has had, oldest first
 */
public record OrderResponse(
        UUID id,
        String orderNumber,
        OrderStatus status,
        String reason,
        String currency,
        BigDecimal subtotal,
        BigDecimal shippingCost,
        BigDecimal taxAmount,
        BigDecimal total,
        List<Item> items,
        Address shippingAddress,
        List<TimelineEntry> timeline,
        Instant placedAt) {

    public record Item(
            String productId,
            String sku,
            String productName,
            BigDecimal unitPrice,
            int quantity,
            BigDecimal lineTotal) {

        private static Item from(OrderItem item) {
            return new Item(item.getProductId(), item.getSku(), item.getProductName(),
                    item.getUnitPrice(), item.getQuantity(), item.getLineTotal());
        }
    }

    public record Address(
            String recipientName,
            String line1,
            String line2,
            String city,
            String region,
            String postalCode,
            String countryCode) {

        private static Address from(ShippingAddress address) {
            return new Address(address.recipientName(), address.line1(), address.line2(),
                    address.city(), address.region(), address.postalCode(), address.countryCode());
        }

        /** Spring logs response bodies through {@code toString}: a start at DEBUG, all at TRACE. */
        @Override
        public String toString() {
            return "Address[redacted]";
        }
    }

    public record TimelineEntry(OrderStatus status, OrderEventType eventType, Instant occurredAt) {

        private static TimelineEntry from(OrderEvent event) {
            return new TimelineEntry(event.getToStatus(), event.getEventType(), event.getOccurredAt());
        }
    }

    /** Reads the lines and the history, so it needs an open transaction for a loaded order. */
    public static OrderResponse from(Order order) {
        return new OrderResponse(
                order.getPublicId(),
                order.getOrderNumber(),
                order.getStatus(),
                reasonFor(order),
                order.getCurrency(),
                order.getSubtotal(),
                order.getShippingCost(),
                order.getTaxAmount(),
                order.getTotal(),
                order.getItems().stream().map(Item::from).toList(),
                Address.from(order.getShippingAddress()),
                order.getEvents().stream().map(TimelineEntry::from).toList(),
                order.getPlacedAt());
    }

    /** {@code CANCELLED} is terminal, so the last event is the cancellation. */
    private static String reasonFor(Order order) {
        return order.getStatus() == OrderStatus.CANCELLED
                ? order.getEvents().getLast().getDetail()
                : null;
    }
}
