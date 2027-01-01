package com.ecommerce.order.gateway;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Whose token goes where, and what happens when this service cannot log in.
 *
 * <p><strong>Verified by breaking it:</strong>
 * <ul>
 *   <li>With {@code CartClient} sending the service token, both cart calls failed: expected
 *       the customer's token, got the service's.</li>
 *   <li>With {@code InventoryClient} sending the signed-in customer's token, all three
 *       inventory calls failed the other way round.</li>
 *   <li>With the signed-in user as the principal instead of the fixed one,
 *       {@code differentCustomersShareOneServiceToken} counted 2 token requests, not
 *       1.</li>
 *   <li>With no read timeout on the token request, {@code aKeycloakThatHangsDoesNotHangTheCall}
 *       failed for all six calls with "execution timed out after 5000 ms".</li>
 * </ul>
 */
class GatewayIdentityTest extends GatewayTestBase {

    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#withTheCustomersToken")
    void cartAndCustomerGetTheCustomersToken(Call call) {
        call.stub.replyWith(StubServer.json(200, call.success));

        call.on(clients);

        assertThat(call.stub.onlyRequest().headers().get("Authorization"))
                .containsExactly("Bearer " + CUSTOMER_TOKEN);
        assertThat(KEYCLOAK.received()).as("no service token was needed").isEmpty();
    }

    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#withTheServiceToken")
    void inventoryAndPaymentGetTheServiceToken(Call call) {
        call.stub.replyWith(StubServer.json(200, call.success));

        call.on(clients);

        assertThat(call.stub.onlyRequest().headers().get("Authorization"))
                .containsExactly("Bearer " + SERVICE_TOKEN);
    }

    @Test
    void theServiceLogsInWithItsOwnCredentials() {
        INVENTORY.replyWith(StubServer.json(200, reservation("COMMITTED")));

        clients.inventory().commit(RESERVATION_ID);

        StubServer.Received login = KEYCLOAK.onlyRequest();
        assertThat(login.method()).isEqualTo("POST");
        assertThat(login.path()).isEqualTo("/token");
        assertThat(login.body()).isEqualTo("grant_type=client_credentials");
        assertThat(login.header("Authorization")).isEqualTo("Basic " + Base64.getEncoder()
                .encodeToString("order-service:order-service-dev-secret".getBytes(StandardCharsets.UTF_8)));
    }

    /** One login for everybody, not one per customer. */
    @Test
    void differentCustomersShareOneServiceToken() {
        INVENTORY.replyWith(StubServer.json(201, reservation("HELD")));
        PAYMENT.replyWith(StubServer.json(201, payment("AUTHORIZED")));

        for (String customer : List.of("first-customer", "second-customer")) {
            signIn(customer);
            Call.RESERVE.on(clients);
            Call.AUTHORIZE.on(clients);
        }

        assertThat(INVENTORY.received()).hasSize(2);
        assertThat(PAYMENT.received()).hasSize(2);
        assertThat(KEYCLOAK.received()).as("service token requests").hasSize(1);
    }

    // ----------------------------------------------------- no service token

    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#withTheServiceToken")
    void withoutAServiceTokenTheCallIsUnavailableAndNeverSent(Call call) {
        List<StubServer.Reply> failures = List.of(
                StubServer.drop(),
                StubServer.json(401, "{\"error\":\"invalid_client\"}"),
                StubServer.json(500, "<html>"),
                StubServer.json(200, "not json"),
                StubServer.json(200, "{}"),
                StubServer.redirectToSelf());

        for (StubServer.Reply failure : failures) {
            KEYCLOAK.reset(failure);
            assertUnavailable(call);
            assertThat(KEYCLOAK.received()).as("token requests").hasSize(1);
        }
        assertThat(call.stub.received()).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#withTheServiceToken")
    void aKeycloakThatHangsDoesNotHangTheCall(Call call) {
        KEYCLOAK.replyWith(KEYCLOAK.hang());

        // Its own deadline, well past the 500ms read timeout: without a timeout on the
        // token request this must fail, not hang the build.
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertUnavailable(call));

        assertThat(KEYCLOAK.received()).hasSize(1);
        assertThat(call.stub.received()).isEmpty();
    }

    /** A failed login is not remembered. */
    @Test
    void theNextCallLogsInAgain() {
        INVENTORY.replyWith(StubServer.json(200, reservation("COMMITTED")));
        KEYCLOAK.replyWith(StubServer.drop());
        assertUnavailable(Call.COMMIT);

        KEYCLOAK.replyWith(StubServer.json(200, TOKEN));

        assertThat(Call.COMMIT.on(clients)).isEqualTo("done");
    }

    private void assertUnavailable(Call call) {
        assertThatThrownBy(() -> call.on(clients))
                .isInstanceOfSatisfying(DownstreamUnavailableException.class, thrown -> {
                    assertThat(thrown.getService()).isEqualTo(call.service);
                    assertThat(thrown).hasMessageContaining("no service token");
                });
    }
}
