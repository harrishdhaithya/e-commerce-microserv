package com.ecommerce.order;

import com.ecommerce.order.gateway.PaymentClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * This service starts while Keycloak and all four neighbours are down.
 *
 * <p>Otherwise one outage would spread to every service restarted during it. The test
 * profile already points the neighbours and the token endpoint at a closed port; the
 * signing keys are added here.
 *
 * <p><strong>Verified by breaking it:</strong> with an {@code issuer-uri} on the client's Keycloak
 * provider, the context failed to load.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/certs")
@ActiveProfiles("test")
class IndependentStartupTest {

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private PaymentClient payments;

    @Test
    void startsWithKeycloakAndEveryNeighbourUnreachable() {
        assertThat(payments).isNotNull();
        assertThat(http.getForEntity("/actuator/health", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }
}
