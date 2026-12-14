package com.ecommerce.payment.gateway;

/**
 * The gateway failed to answer.
 *
 * <p>Maps to <strong>504</strong>. Deliberately not the same as a decline: nobody
 * refused anything, so the outcome is genuinely unknown and a retry with the same
 * idempotency key is the correct response. Phase 2's synchronous order-service will
 * not retry, which is precisely the gap Phase 3 closes.
 *
 * <p>Lives beside {@link PaymentGateway} rather than in {@code domain}, because "the
 * provider did not answer" is an adapter's failure, not a payment-domain fact. The
 * domain already says all it has to about this case — {@code AttemptOutcome.TIMEOUT}
 * and a payment left {@code PENDING} — and a domain that also named the gateway would
 * know it had one, which is the coupling this port exists to prevent.
 */
public class GatewayUnavailableException extends RuntimeException {

    public GatewayUnavailableException(String message) {
        super(message);
    }
}
