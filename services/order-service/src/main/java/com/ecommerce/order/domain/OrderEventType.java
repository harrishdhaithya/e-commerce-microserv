package com.ecommerce.order.domain;

/**
 * Why an order changed status.
 *
 * <p>Separate from the status because one status can be reached for several reasons:
 * {@code CANCELLED} may mean no stock, a declined payment or a change of mind, and the
 * history has to say which.
 */
public enum OrderEventType {
    ORDER_PLACED,
    STOCK_RESERVED,
    STOCK_REJECTED,
    PAYMENT_AUTHORIZED,
    PAYMENT_FAILED,
    RESERVATION_COMMITTED,
    CANCELLED_BY_CUSTOMER,
    /** The Phase 3 saga deadline passed. Not for a service that failed to answer. */
    TIMED_OUT,
    SHIPPED,
    DELIVERED
}
