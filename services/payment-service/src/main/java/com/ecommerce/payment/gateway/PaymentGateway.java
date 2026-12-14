package com.ecommerce.payment.gateway;

import java.math.BigDecimal;

/**
 * The payment provider.
 *
 * <p>An interface with one simulated implementation, which is the point: the
 * simulation's crudeness is confined to a single class, and the service above it is
 * written against the shape a real provider has. Swapping in a real gateway means
 * writing one class and changing no business logic.
 *
 * <p>Every method takes an idempotency key, because that is how real providers
 * deduplicate and because it is the only safe answer to an unanswered call.
 */
public interface PaymentGateway {

    /** Ask the issuer to hold funds. */
    GatewayResult authorize(String idempotencyKey, BigDecimal amount, String currency);

    /** Take funds previously held. */
    GatewayResult capture(String idempotencyKey, String gatewayReference, BigDecimal amount);

    /** Release funds previously held, taking nothing. */
    GatewayResult voidAuthorization(String idempotencyKey, String gatewayReference);
}
