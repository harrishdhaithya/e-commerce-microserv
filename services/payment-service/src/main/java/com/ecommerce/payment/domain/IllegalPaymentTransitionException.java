package com.ecommerce.payment.domain;

import java.util.UUID;

/**
 * A caller asked for a state change the lifecycle forbids.
 *
 * <p>Maps to 409. Distinct from a decline, which is a 402 and not an error at all:
 * this one means the caller's model of the payment is stale or wrong.
 */
public class IllegalPaymentTransitionException extends RuntimeException {

    private final PaymentStatus from;
    private final PaymentStatus to;

    public IllegalPaymentTransitionException(UUID publicId, PaymentStatus from, PaymentStatus to) {
        super("Payment %s is %s and cannot become %s".formatted(publicId, from, to));
        this.from = from;
        this.to = to;
    }

    public PaymentStatus getFrom() {
        return from;
    }

    public PaymentStatus getTo() {
        return to;
    }
}
