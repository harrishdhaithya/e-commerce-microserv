package com.ecommerce.order.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * The order lifecycle.
 *
 * <p>Each constant knows which states it may move to, so the rules live in one place. The
 * same machine drives the synchronous checkout in Phase 2 and the saga in Phase 3, where
 * Kafka redelivers and "reserve stock for an order that already has it" stops being
 * hypothetical.
 */
public enum OrderStatus {

    /** Recorded; nothing has been asked of any other service yet. */
    PENDING,

    /** Inventory is holding the stock. */
    STOCK_RESERVED,

    /**
     * Payment authorized, reservation not yet committed.
     *
     * <p>The one state with no failure exit. In Phase 2 it is never committed: if anything
     * fails from here, the whole order rolls back although it was paid for. Phase 3 saves
     * each step, and will have to say what happens next.
     */
    PAID,

    /** Reservation committed. Checkout is complete. */
    CONFIRMED,

    SHIPPED,

    /** Terminal for the happy path. */
    DELIVERED,

    /** Refused for a known reason: no stock, a declined payment, or the customer. */
    CANCELLED,

    /** Abandoned without a clear answer. Distinct from CANCELLED, where somebody said no. */
    FAILED;

    private static final Set<OrderStatus> NONE = EnumSet.noneOf(OrderStatus.class);

    public Set<OrderStatus> allowedNext() {
        return switch (this) {
            case PENDING -> EnumSet.of(STOCK_RESERVED, CANCELLED, FAILED);
            case STOCK_RESERVED -> EnumSet.of(PAID, CANCELLED, FAILED);
            case PAID -> EnumSet.of(CONFIRMED);
            // No REFUNDED: payment-service cannot refund, so the state would claim
            // money was returned when it was not.
            case CONFIRMED -> EnumSet.of(SHIPPED);
            case SHIPPED -> EnumSet.of(DELIVERED);
            case DELIVERED, CANCELLED, FAILED -> NONE;
        };
    }

    public boolean canMoveTo(OrderStatus next) {
        return allowedNext().contains(next);
    }

    public boolean isTerminal() {
        return allowedNext().isEmpty();
    }
}
