package com.ecommerce.order.domain;

import java.util.UUID;

/**
 * A caller asked for a state change the lifecycle forbids.
 *
 * <p>Maps to 409. Deliberately not an {@link IllegalArgumentException}, which the shared
 * handler maps to 400: the request was well formed, but the caller's view of the order is
 * stale or wrong.
 */
public class IllegalOrderTransitionException extends RuntimeException {

    private final OrderStatus from;
    private final OrderStatus to;

    public IllegalOrderTransitionException(UUID publicId, OrderStatus from, OrderStatus to) {
        super("Order %s is %s and cannot become %s".formatted(publicId, from, to));
        this.from = from;
        this.to = to;
    }

    public OrderStatus getFrom() {
        return from;
    }

    public OrderStatus getTo() {
        return to;
    }
}
