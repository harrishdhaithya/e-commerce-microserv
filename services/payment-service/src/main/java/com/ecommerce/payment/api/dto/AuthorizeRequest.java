package com.ecommerce.payment.api.dto;

import com.ecommerce.payment.domain.MethodType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * An authorization request from {@code order-service}.
 *
 * <p><strong>The amount is trusted, and the service specification said it should not
 * be.</strong> {@code docs/services/payment-service.md} requires the amount to be
 * re-derived from the order rather than taken from the caller — but deriving it means
 * calling order-service, which is the service calling this one. That is a cycle, so
 * the rule cannot hold as written.
 *
 * <p>What holds instead: {@code /authorize} is service-to-service, requires
 * {@code ADMIN}, and is never routed to browsers. The amount is trusted because the
 * caller is. Same reasoning puts {@code customerId} in this body rather than reading
 * it from the JWT — when the caller is order-service, the token belongs to
 * order-service and carries no customer.
 *
 * <p>The underlying guidance is still right; it was simply written for a
 * customer-facing endpoint. An orchestrated one needs service identity to mean
 * something, which is Phase 3 work.
 *
 * @param idempotencyKey mandatory. Makes a retry safe after a response the caller
 *                       never saw — the one failure mode this endpoint cannot avoid.
 */
public record AuthorizeRequest(

        @NotBlank @Size(max = 36)
        String orderId,

        @NotBlank @Size(max = 36)
        String customerId,

        @NotNull
        @DecimalMin(value = "0.01", message = "must be at least 0.01")
        @Digits(integer = 15, fraction = 4)
        BigDecimal amount,

        @NotBlank @Size(min = 3, max = 3)
        String currency,

        @NotNull
        MethodType methodType,

        @NotBlank @Size(max = 100)
        String idempotencyKey) {
}
