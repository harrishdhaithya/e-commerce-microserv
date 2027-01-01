package com.ecommerce.order.gateway;

import java.util.UUID;

/**
 * payment-service's answer to a request to hold funds. A decline is a result, not an
 * exception: it is expected traffic, and the compiler makes the caller handle it.
 */
public sealed interface AuthorizationResult {

    /** @param paymentId needed later to capture or void the payment */
    record Authorized(UUID paymentId) implements AuthorizationResult {
    }

    record Declined(String reason) implements AuthorizationResult {
    }
}
