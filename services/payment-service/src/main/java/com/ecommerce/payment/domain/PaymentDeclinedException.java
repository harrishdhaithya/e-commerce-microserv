package com.ecommerce.payment.domain;

/**
 * The issuer said no.
 *
 * <p>Maps to <strong>402 Payment Required</strong>, and is logged nowhere near ERROR.
 * A decline is ordinary traffic: the saga's job is to cancel the order and tell the
 * customer, not to page anyone. Treating it as a fault is how a payment service ends
 * up with an alert channel nobody reads.
 */
public class PaymentDeclinedException extends RuntimeException {

    private final String reason;

    public PaymentDeclinedException(String reason) {
        super("Payment declined: " + reason);
        this.reason = reason;
    }

    public String getReason() {
        return reason;
    }
}
