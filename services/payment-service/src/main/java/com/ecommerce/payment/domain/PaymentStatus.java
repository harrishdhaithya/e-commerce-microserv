package com.ecommerce.payment.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * The payment lifecycle.
 *
 * <p>Each constant knows which states it may move to, so an illegal transition is a
 * compile-time-visible fact in one place rather than a condition scattered across the
 * service. Phase 3 makes this load-bearing: Kafka redelivers, so
 * "capture an already-captured payment" stops being hypothetical.
 */
public enum PaymentStatus {

    /**
     * Row written; the gateway's answer is not known.
     *
     * <p>Not a transient state. A gateway timeout <em>leaves</em> a payment here and
     * persists it, because nobody refused anything and the true outcome is genuinely
     * unknown. A stuck PENDING payment is exactly the orphan the saga has to resolve,
     * and a retry carrying the original idempotency key is what resolves it.
     */
    PENDING,

    /** Funds held by the issuer. The saga's green light. */
    AUTHORIZED,

    /** Funds taken. Terminal for the happy path. */
    CAPTURED,

    /** Declined, or the gateway errored. Terminal: the order gets cancelled. */
    FAILED,

    /** Authorization released without capture. The compensation outcome. */
    VOIDED;

    private static final Set<PaymentStatus> NONE = EnumSet.noneOf(PaymentStatus.class);

    public Set<PaymentStatus> allowedNext() {
        return switch (this) {
            case PENDING -> EnumSet.of(AUTHORIZED, FAILED);
            case AUTHORIZED -> EnumSet.of(CAPTURED, VOIDED);
            // Terminal. A capture cannot be undone here: that would be a refund,
            // which is a separate record and is not built yet.
            case CAPTURED, FAILED, VOIDED -> NONE;
        };
    }

    public boolean canMoveTo(PaymentStatus next) {
        return allowedNext().contains(next);
    }

    public boolean isTerminal() {
        return allowedNext().isEmpty();
    }
}
