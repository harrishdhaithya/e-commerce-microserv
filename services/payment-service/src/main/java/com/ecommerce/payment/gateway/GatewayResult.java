package com.ecommerce.payment.gateway;

import com.ecommerce.payment.domain.AttemptOutcome;

/**
 * What the gateway said.
 *
 * <p>A value object rather than an exception, because every outcome here — including
 * the failures — is something the caller must <em>record</em> before deciding what it
 * means. Throwing from the gateway would roll back the attempt row that explains why
 * the payment failed, which is the one piece of evidence anyone ever asks for.
 *
 * @param outcome        what happened
 * @param reference      the provider's id for the interaction, when there is one
 * @param declineReason  issuer wording, for {@code DECLINED} only
 * @param brand          card brand, display only
 * @param last4          last four digits, display only
 */
public record GatewayResult(
        AttemptOutcome outcome,
        String reference,
        String declineReason,
        String brand,
        String last4) {

    public static GatewayResult success(String reference, String brand, String last4) {
        return new GatewayResult(AttemptOutcome.SUCCESS, reference, null, brand, last4);
    }

    public static GatewayResult declined(String reason) {
        return new GatewayResult(AttemptOutcome.DECLINED, null, reason, null, null);
    }

    public static GatewayResult timeout() {
        return new GatewayResult(AttemptOutcome.TIMEOUT, null, null, null, null);
    }

    public static GatewayResult error() {
        return new GatewayResult(AttemptOutcome.ERROR, null, null, null, null);
    }

    public boolean isSuccess() {
        return outcome == AttemptOutcome.SUCCESS;
    }

    /**
     * True when the outcome is unknown rather than negative.
     *
     * <p>The distinction drives everything downstream: a decline is final and the
     * order is cancelled, whereas an unanswered call means the payment may well have
     * succeeded and must be retried with the same idempotency key, never re-issued.
     */
    public boolean isIndeterminate() {
        return outcome == AttemptOutcome.TIMEOUT || outcome == AttemptOutcome.ERROR;
    }
}
