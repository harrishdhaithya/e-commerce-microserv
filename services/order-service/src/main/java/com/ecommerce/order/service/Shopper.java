package com.ecommerce.order.service;

import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Who is checking out, lifted out of a validated JWT so that the checkout never handles one.
 *
 * @param customerId Keycloak's {@code sub}
 * @param email      copied onto the order; may be missing, which checkout refuses
 * @param token      passed on to cart-service and customer-service, which find the owner in it
 */
public record Shopper(String customerId, String email, String token) {

    public static Shopper from(Jwt jwt) {
        return new Shopper(jwt.getSubject(), jwt.getClaimAsString("email"), jwt.getTokenValue());
    }

    /** Withholds the email and, above all, the token. */
    @Override
    public String toString() {
        return "Shopper[" + customerId + "]";
    }
}
