package com.ecommerce.payment.domain;

/**
 * The gateway failed to answer.
 *
 * <p>Maps to <strong>504</strong>. Deliberately not the same as a decline: nobody
 * refused anything, so the outcome is genuinely unknown and a retry with the same
 * idempotency key is the correct response. Phase 2's synchronous order-service will
 * not retry, which is precisely the gap Phase 3 closes.
 */
public class GatewayUnavailableException extends RuntimeException {

    public GatewayUnavailableException(String message) {
        super(message);
    }
}
