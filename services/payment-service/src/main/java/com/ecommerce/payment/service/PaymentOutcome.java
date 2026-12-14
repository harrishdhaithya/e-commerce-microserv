package com.ecommerce.payment.service;

import com.ecommerce.payment.domain.AttemptOutcome;
import com.ecommerce.payment.domain.Payment;

/**
 * The result of a payment operation, as a value rather than an exception.
 *
 * <p><strong>This type exists to keep the attempt log alive.</strong> If
 * {@link PaymentService} threw on a decline, Spring would mark the transaction
 * rollback-only and the {@code payment_attempts} row recording <em>why</em> the
 * payment failed would be discarded along with it — losing the one piece of evidence
 * anyone ever asks for. So the service commits the record and returns what happened;
 * the controller, running after that commit, turns it into 402 or 504.
 *
 * <p>The alternative is a {@code REQUIRES_NEW} transaction around every attempt write,
 * which works but puts a second transaction on the hot path purely for logging.
 *
 * @param payment       the payment as persisted
 * @param outcome       what the gateway said
 * @param declineReason issuer wording, for {@code DECLINED} only
 * @param replayed      true when an idempotency key matched and no gateway call was
 *                      made. Lets the controller answer 200 instead of 201 — the
 *                      resource was not created by this request.
 */
public record PaymentOutcome(
        Payment payment,
        AttemptOutcome outcome,
        String declineReason,
        boolean replayed) {

    static PaymentOutcome fresh(Payment payment, AttemptOutcome outcome, String declineReason) {
        return new PaymentOutcome(payment, outcome, declineReason, false);
    }

    static PaymentOutcome replay(Payment payment, AttemptOutcome outcome, String declineReason) {
        return new PaymentOutcome(payment, outcome, declineReason, true);
    }

    public boolean isSuccess() {
        return outcome == AttemptOutcome.SUCCESS;
    }
}
