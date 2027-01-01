package com.ecommerce.order.gateway;

import com.ecommerce.order.config.OrderProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Payments, in payment-service.
 *
 * <p>Sends this service's <strong>own</strong> token: the endpoints require {@code ADMIN}.
 * That token names no customer, so the customer's id travels in the body.
 */
@Component
public class PaymentClient {

    private final Downstream payments;
    private final ServiceTokens tokens;

    PaymentClient(OrderProperties properties, ClientHttpRequestFactory requestFactory,
                  ObjectMapper json, ServiceTokens tokens) {
        this.payments = new Downstream(
                "payment-service", properties.paymentBaseUrl(), requestFactory, json);
        this.tokens = tokens;
    }

    /**
     * Holds the money without taking it.
     *
     * <p>The idempotency key comes from the order, so asking again for the same order
     * returns the first answer instead of holding the money twice. Nothing asks again
     * yet.
     *
     * <p>A success counts only if the payment is {@code AUTHORIZED}. A repeated key also
     * succeeds for a payment that has since been voided, which holds no money.
     */
    public AuthorizationResult authorize(UUID orderId, String customerId, BigDecimal amount,
                                         String currency) {
        Downstream.Answer answer = payments.send(tokens::current, HttpMethod.POST,
                "/api/payments/authorize",
                new AuthorizeBody(orderId, customerId, amount, currency, "CARD", orderId + "-auth"));
        if (answer.is(402)) {
            // The customer sees this, so the fallback must not name a service.
            return new AuthorizationResult.Declined(
                    answer.statedReason().orElse("Payment declined"));
        }
        return new AuthorizationResult.Authorized(
                answer.require(PaymentBody.class, PaymentBody::isAuthorized).id());
    }

    /** Takes the money held by {@link #authorize}. */
    public void capture(UUID paymentId) {
        payments.send(tokens::current, HttpMethod.POST,
                "/api/payments/{id}/capture", null, paymentId).requireDone();
    }

    /** Lets go of the money held by {@link #authorize}, taking none of it. */
    public void voidAuthorization(UUID paymentId) {
        payments.send(tokens::current, HttpMethod.POST,
                "/api/payments/{id}/void", null, paymentId).requireDone();
    }

    private record AuthorizeBody(
            UUID orderId,
            String customerId,
            BigDecimal amount,
            String currency,
            String methodType,
            String idempotencyKey) {
    }

    private record PaymentBody(UUID id, String status) {

        private boolean isAuthorized() {
            return id != null && "AUTHORIZED".equals(status);
        }
    }
}
