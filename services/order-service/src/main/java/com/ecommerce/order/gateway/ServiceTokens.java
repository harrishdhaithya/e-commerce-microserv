package com.ecommerce.order.gateway;

import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;

/**
 * This service's own token, for the endpoints that require {@code ADMIN}.
 *
 * <p>The principal is fixed. Spring caches tokens per principal, so using the signed-in
 * customer would fetch and keep a separate service token for every customer.
 *
 * <p>No locking: several first calls at once may each fetch a token, and each one works.
 */
@Component
class ServiceTokens {

    /** Both the client registration in application.yml and the fixed principal. */
    static final String SERVICE_LOGIN = "order-service";

    private final OAuth2AuthorizedClientManager manager;

    ServiceTokens(OAuth2AuthorizedClientManager manager) {
        this.manager = manager;
    }

    /**
     * The cached token, or a new one if it is missing or about to expire.
     *
     * @throws OAuth2AuthorizationException if Keycloak did not issue one
     */
    String current() {
        OAuth2AuthorizedClient client = manager.authorize(
                OAuth2AuthorizeRequest.withClientRegistrationId(SERVICE_LOGIN)
                        .principal(SERVICE_LOGIN)
                        .build());
        if (client == null) {
            // Only possible if the registration stops being client_credentials.
            throw new IllegalStateException("No service login is configured");
        }
        return client.getAccessToken().getTokenValue();
    }
}
