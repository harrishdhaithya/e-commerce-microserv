package com.ecommerce.payment.service;

import com.ecommerce.payment.domain.MethodType;

import java.math.BigDecimal;

/**
 * Everything needed to authorize, gathered into one argument.
 *
 * <p>A record rather than six parameters: {@code orderId}, {@code customerId} and
 * {@code idempotencyKey} are all strings, and a call site that transposes two of them
 * compiles cleanly and fails in production.
 */
public record AuthorizeCommand(
        String orderId,
        String customerId,
        BigDecimal amount,
        String currency,
        MethodType methodType,
        String idempotencyKey,
        String correlationId) {
}
