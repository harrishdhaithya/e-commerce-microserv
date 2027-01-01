package com.ecommerce.order.gateway;

import com.ecommerce.order.config.OrderProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.ClientHttpRequestFactory;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * No answer, and the wrong answer.
 *
 * <p><strong>Verified by breaking it:</strong>
 * <ul>
 *   <li>With no read timeout on the services, the hanging-service test failed for all nine
 *       calls and the stalled body did too, with "execution timed out after 5000 ms".</li>
 *   <li>With {@code -Djdk.httpclient.enableAllMethodRetry=true}, every dropped
 *       {@code POST} and {@code DELETE} arrived twice: "Expected size: 1 but was: 2", on
 *       new and on reused connections.</li>
 *   <li>With {@code Redirects.FOLLOW}, every redirected one arrived five times:
 *       "Expected size: 1 but was: 5".</li>
 *   <li>With {@code authorize} treating {@code 409} as a decline,
 *       {@code anOrderThatAlreadyHasAPaymentIsRejectedNotDeclined} failed: nothing was
 *       thrown.</li>
 *   <li>With a cart issue checked for its type alone,
 *       {@code aCartIssueMissingWhatTheCustomerIsToldIsUnavailable} failed: nothing was
 *       thrown.</li>
 * </ul>
 */
class GatewayFailureTest extends GatewayTestBase {

    /** Well past the 500ms read timeout. Without a deadline, a missing timeout hangs. */
    private static final Duration DEADLINE = Duration.ofSeconds(5);

    @Autowired
    private OrderProperties properties;
    @Autowired
    private ClientHttpRequestFactory requestFactory;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private ServiceTokens tokens;

    // -------------------------------------------------- no answer: unavailable

    @ParameterizedTest
    @EnumSource(Call.class)
    void aRefusedConnectionIsUnavailable(Call call) {
        // Port 1: nothing listens there.
        String nowhere = "http://localhost:1";
        var unreachable = new OrderProperties(nowhere, nowhere, nowhere, nowhere,
                properties.connectTimeout(), properties.readTimeout());
        var unreachableClients = new Clients(
                new CartClient(unreachable, requestFactory, json),
                new CustomerClient(unreachable, requestFactory, json),
                new InventoryClient(unreachable, requestFactory, json, tokens),
                new PaymentClient(unreachable, requestFactory, json, tokens));

        assertUnavailable(call, unreachableClients);
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void aServiceThatHangsIsUnavailableAfterTheReadTimeout(Call call) {
        call.stub.replyWith(call.stub.hang());

        long started = System.nanoTime();
        assertTimeoutPreemptively(DEADLINE, () -> assertUnavailable(call, clients));
        Duration waited = Duration.ofNanos(System.nanoTime() - started);

        // It really waited for the timeout, rather than failing early for another reason.
        assertThat(waited).isGreaterThanOrEqualTo(properties.readTimeout().minusMillis(50));
    }

    /** The headers arrived in time, so only a timeout on the whole response catches this. */
    @Test
    void aBodyThatStallsIsUnavailableToo() {
        CART.replyWith(CART.stallAfter(200));

        assertTimeoutPreemptively(DEADLINE, () -> assertUnavailable(Call.VALIDATE_CART, clients));
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    void aServerErrorIsUnavailable(Call call) {
        for (int status : List.of(500, 503, 504)) {
            call.stub.replyWith(StubServer.error(status, "internal detail"));
            assertUnavailable(call, clients);
        }
    }

    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#returningData")
    void aSuccessNobodyCanUseIsUnavailable(Call call) {
        for (String body : List.of("", "not json", "null", "{}", "[]")) {
            call.stub.replyWith(StubServer.json(200, body));
            assertUnavailable(call, clients);
        }
    }

    /** The rest of the body is fine, so only the completeness check can catch these. */
    @Test
    void aSuccessMissingOneRequiredFieldIsUnavailable() {
        RENAMED_FIELDS.forEach(missing -> {
            String body = missing.call.success.replace(
                    "\"" + missing.field + "\":", "\"renamed\":");
            assertThat(body).isNotEqualTo(missing.call.success);
            missing.call.stub.replyWith(StubServer.json(200, body));
            assertUnavailable(missing.call, clients);
        });
    }

    /** The customer is told what changed, so a change nobody can describe is no answer. */
    @Test
    void aCartIssueMissingWhatTheCustomerIsToldIsUnavailable() {
        for (String issue : List.of(
                "{\"productName\":\"Lamp\",\"type\":\"UNAVAILABLE\"}",
                "{\"productId\":\"p-1\",\"type\":\"UNAVAILABLE\"}",
                "{\"productId\":\"p-1\",\"productName\":\"Lamp\"}",
                "{\"productId\":\"p-1\",\"productName\":\"Lamp\",\"type\":\"PRICE_CHANGED\",\"newPrice\":1}",
                "{\"productId\":\"p-1\",\"productName\":\"Lamp\",\"type\":\"PRICE_CHANGED\",\"oldPrice\":1}")) {
            CART.replyWith(StubServer.json(200, """
                    {"valid":false,"issues":[%s],"cart":%s}""".formatted(issue, CART_BODY)));
            assertUnavailable(Call.VALIDATE_CART, clients);
        }
    }

    private record Missing(Call call, String field) {
    }

    private static final List<Missing> RENAMED_FIELDS = List.of(
            new Missing(Call.VALIDATE_CART, "valid"),
            new Missing(Call.VALIDATE_CART, "issues"),
            new Missing(Call.VALIDATE_CART, "cart"),
            new Missing(Call.VALIDATE_CART, "currency"),
            new Missing(Call.VALIDATE_CART, "items"),
            new Missing(Call.VALIDATE_CART, "productId"),
            new Missing(Call.VALIDATE_CART, "sku"),
            new Missing(Call.VALIDATE_CART, "productName"),
            new Missing(Call.VALIDATE_CART, "unitPrice"),
            new Missing(Call.VALIDATE_CART, "quantity"),
            new Missing(Call.FIND_ADDRESS, "recipientName"),
            new Missing(Call.FIND_ADDRESS, "line1"),
            new Missing(Call.FIND_ADDRESS, "city"),
            new Missing(Call.FIND_ADDRESS, "postalCode"),
            new Missing(Call.FIND_ADDRESS, "countryCode"),
            new Missing(Call.RESERVE, "id"),
            new Missing(Call.AUTHORIZE, "id"),
            new Missing(Call.AUTHORIZE, "status"));

    /** A repeated idempotency key succeeds for a voided payment too. It holds no money. */
    @Test
    void anAuthorizationThatIsNotAuthorizedIsUnavailable() {
        for (String status : List.of("PENDING", "CAPTURED", "FAILED", "VOIDED")) {
            PAYMENT.replyWith(StubServer.json(200, payment(status)));
            assertUnavailable(Call.AUTHORIZE, clients);
        }
    }

    // ------------------------------------------------- wrong answer: rejected

    @ParameterizedTest
    @EnumSource(Call.class)
    void anyOtherRefusalIsRejected(Call call) {
        for (int status : List.of(400, 401, 403)) {
            call.stub.replyWith(StubServer.error(status, "internal detail"));
            assertRejected(call, status);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Call.class, names = {"COMMIT", "RELEASE", "CAPTURE", "VOID"})
    void beingTooLateIsRejected(Call call) {
        for (int status : List.of(409, 404)) {
            call.stub.replyWith(StubServer.error(status, "already EXPIRED"));
            assertRejected(call, status);
        }
    }

    /**
     * payment-service answers 409 when the order already has a payment, which may be
     * holding money. Calling that a decline would let checkout cancel the order anyway.
     */
    @Test
    void anOrderThatAlreadyHasAPaymentIsRejectedNotDeclined() {
        PAYMENT.replyWith(StubServer.error(409, "Order already has a payment"));
        assertRejected(Call.AUTHORIZE, 409);
    }

    /** Spring Security's 401 has no body at all. */
    @Test
    void aRefusalWithoutABodyIsRejected() {
        CART.replyWith(StubServer.json(401, ""));
        assertRejected(Call.VALIDATE_CART, 401);
    }

    // ------------------------------------------------------------- sent once

    /**
     * The work may have been done before the connection dropped, so sending it again could
     * do it twice.
     */
    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#writes")
    void aWriteIsSentOnceWhenTheConnectionDrops(Call call) {
        call.stub.replyWith(StubServer.drop());

        assertUnavailable(call, clients);

        assertThat(call.stub.received()).as("requests that arrived").hasSize(1);
    }

    /** On a reused connection, where HTTP clients are most tempted to try again. */
    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#writes")
    void aWriteIsSentOnceWhenAReusedConnectionDrops(Call call) {
        call.stub.replyWith(StubServer.json(200, call.success));
        call.on(clients);
        call.stub.reset(StubServer.drop());

        assertUnavailable(call, clients);

        assertThat(call.stub.received()).as("requests that arrived").hasSize(1);
    }

    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#writes")
    void aWriteIsSentOnceWhenTheAnswerIsARedirect(Call call) {
        call.stub.replyWith(StubServer.redirectToSelf());

        assertUnavailable(call, clients);

        assertThat(call.stub.received()).as("requests that arrived").hasSize(1);
    }

    @ParameterizedTest
    @MethodSource("com.ecommerce.order.gateway.GatewayTestBase$Call#writes")
    void aWriteIsSentOnceWhenTheServiceIsOverloaded(Call call) {
        call.stub.replyWith(StubServer.error(503, "try later"));

        assertUnavailable(call, clients);

        assertThat(call.stub.received()).as("requests that arrived").hasSize(1);
    }

    /** The HTTP client may ask twice here, which is accepted because it only reads. */
    @Test
    void aReadIsUnavailableWhenTheConnectionDrops() {
        CUSTOMER.replyWith(StubServer.drop());

        assertUnavailable(Call.FIND_ADDRESS, clients);
    }

    private static void assertUnavailable(Call call, Clients clients) {
        var thrown = catchThrowableOfType(
                DownstreamUnavailableException.class, () -> call.on(clients));
        assertThat(thrown).as("%s should have been unavailable", call).isNotNull();
        assertThat(thrown.getService()).isEqualTo(call.service);
    }

    private void assertRejected(Call call, int status) {
        assertThatThrownBy(() -> call.on(clients))
                .isInstanceOfSatisfying(DownstreamRejectedException.class, thrown -> {
                    assertThat(thrown.getService()).isEqualTo(call.service);
                    assertThat(thrown.getStatus()).isEqualTo(status);
                });
    }
}
