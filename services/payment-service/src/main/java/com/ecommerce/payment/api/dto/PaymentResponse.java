package com.ecommerce.payment.api.dto;

import com.ecommerce.payment.domain.MethodType;
import com.ecommerce.payment.domain.Payment;
import com.ecommerce.payment.domain.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A payment as the API shows it.
 *
 * <p>{@code declineReason} is carried here as well as in the 402 body so that a later
 * {@code GET} can still say why — the status alone only says {@code FAILED}.
 */
public record PaymentResponse(
        UUID id,
        String orderId,
        PaymentStatus status,
        BigDecimal amount,
        String currency,
        BigDecimal amountCaptured,
        MethodType methodType,
        String methodBrand,
        String methodLast4,
        String gatewayReference,
        String declineReason,
        Instant createdAt,
        Instant updatedAt) {

    public static PaymentResponse from(Payment payment) {
        return from(payment, null);
    }

    public static PaymentResponse from(Payment payment, String declineReason) {
        return new PaymentResponse(
                payment.getPublicId(),
                payment.getOrderId(),
                payment.getStatus(),
                payment.getAmount(),
                payment.getCurrency(),
                payment.getAmountCaptured(),
                payment.getMethodType(),
                payment.getMethodBrand(),
                payment.getMethodLast4(),
                payment.getGatewayReference(),
                declineReason,
                payment.getCreatedAt(),
                payment.getUpdatedAt());
    }
}
