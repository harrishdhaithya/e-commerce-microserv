package com.ecommerce.payment.api.dto;

import com.ecommerce.payment.domain.AttemptOperation;
import com.ecommerce.payment.domain.AttemptOutcome;
import com.ecommerce.payment.domain.PaymentAttempt;

import java.time.Instant;

/** One line of the attempt log. */
public record AttemptResponse(
        int attemptNumber,
        AttemptOperation operation,
        AttemptOutcome outcome,
        String declineReason,
        String gatewayReference,
        String correlationId,
        Instant attemptedAt) {

    public static AttemptResponse from(PaymentAttempt attempt) {
        return new AttemptResponse(
                attempt.getAttemptNumber(),
                attempt.getOperation(),
                attempt.getOutcome(),
                attempt.getDeclineReason(),
                attempt.getGatewayReference(),
                attempt.getCorrelationId(),
                attempt.getAttemptedAt());
    }
}
