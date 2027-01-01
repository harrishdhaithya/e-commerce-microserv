package com.ecommerce.order.api.dto;

import com.ecommerce.order.domain.OrderStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of a customer's order history. Filled directly by the query in
 * {@code OrderRepository}, so the component order matters there.
 *
 * @param itemCount units, not lines
 */
public record OrderSummaryResponse(
        UUID id,
        String orderNumber,
        OrderStatus status,
        BigDecimal total,
        String currency,
        long itemCount,
        Instant placedAt) {
}
