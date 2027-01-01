package com.ecommerce.order.gateway;

import com.ecommerce.order.domain.ShippingAddress;
import com.ecommerce.order.gateway.CartValidation.Issue;
import com.ecommerce.order.gateway.StubServer.Received;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What each call sends, and what it makes of a yes and of an expected no. */
@Import(GatewayCallsTest.CallingController.class)
class GatewayCallsTest extends GatewayTestBase {

    @Autowired
    private ObjectMapper json;

    @Autowired
    private MockMvc mockMvc;

    @ParameterizedTest
    @EnumSource(Call.class)
    void sendsTheAgreedMethodAndPath(Call call) {
        call.stub.replyWith(StubServer.json(200, call.success));

        call.on(clients);

        Received request = call.stub.onlyRequest();
        assertThat(request.method()).isEqualTo(call.method.name());
        assertThat(request.path()).isEqualTo(call.path);
        if (call != Call.RESERVE && call != Call.AUTHORIZE) {
            assertThat(request.body()).isEmpty();
        }
    }

    // -------------------------------------------------------------------- yes

    @Test
    void aValidCartComesBackWithItsLines() {
        CART.replyWith(StubServer.json(200, VALID_CART));

        CartValidation result = clients.cart().validate(CUSTOMER_TOKEN);

        assertThat(result.valid()).isTrue();
        assertThat(result.issues()).isEmpty();
        assertThat(result.cart().currency()).isEqualTo("USD");
        assertThat(result.cart().items()).singleElement().satisfies(line -> {
            assertThat(line.productId()).isEqualTo("p-1");
            assertThat(line.sku()).isEqualTo("SKU-1");
            assertThat(line.productName()).isEqualTo("Headphones");
            assertThat(line.unitPrice()).isEqualByComparingTo("179");
            assertThat(line.quantity()).isEqualTo(2);
        });
    }

    /**
     * An issue is an answer, not a failure: cart-service reports a product that is missing
     * or discontinued as {@code UNAVAILABLE}, and keeps its line in the cart.
     */
    @Test
    void aCartThatChangedComesBackWithItsIssues() {
        CART.replyWith(StubServer.json(200, """
                {"valid":false,"issues":[
                  {"productId":"p-1","productName":"Headphones","type":"PRICE_CHANGED",
                   "oldPrice":179.0000,"newPrice":189.00},
                  {"productId":"p-2","productName":"Cable","type":"UNAVAILABLE",
                   "oldPrice":null,"newPrice":null}],
                 "cart":%s}""".formatted(CART_BODY)));

        CartValidation result = clients.cart().validate(CUSTOMER_TOKEN);

        assertThat(result.valid()).isFalse();
        assertThat(result.issues()).hasSize(2);
        Issue changed = result.issues().get(0);
        assertThat(changed.productId()).isEqualTo("p-1");
        assertThat(changed.type()).isEqualTo(Issue.Type.PRICE_CHANGED);
        assertThat(changed.oldPrice()).isEqualByComparingTo("179");
        assertThat(changed.newPrice()).isEqualByComparingTo("189");
        Issue gone = result.issues().get(1);
        assertThat(gone.productId()).isEqualTo("p-2");
        assertThat(gone.productName()).isEqualTo("Cable");
        assertThat(gone.type()).isEqualTo(Issue.Type.UNAVAILABLE);
    }

    @Test
    void anAddressIsReadyToCopyOntoAnOrder() {
        CUSTOMER.replyWith(StubServer.json(200, ADDRESS));

        assertThat(clients.customer().findAddress(CUSTOMER_TOKEN, ADDRESS_ID))
                .contains(new ShippingAddress("Ada Lovelace", "1 Analytical Way", null,
                        "London", null, "N1 1AA", "GB"));
    }

    @Test
    void reservingSendsTheLineAndReturnsTheReservationId() throws Exception {
        INVENTORY.replyWith(StubServer.json(201, reservation("HELD")));

        ReservationResult result = clients.inventory().reserve(ORDER_ID, "SKU-1", 2);

        assertThat(result).isEqualTo(new ReservationResult.Reserved(RESERVATION_ID));
        assertThat(json.readTree(INVENTORY.onlyRequest().body())).isEqualTo(json.readTree("""
                {"orderId":"%s","sku":"SKU-1","quantity":2}""".formatted(ORDER_ID)));
    }

    /** 201 is a new authorization, 200 the repeat of one. Both hold the money. */
    @ParameterizedTest
    @ValueSource(ints = {201, 200})
    void authorizingSendsThePaymentAndReturnsItsId(int status) throws Exception {
        PAYMENT.replyWith(StubServer.json(status, payment("AUTHORIZED")));

        AuthorizationResult result = clients.payment().authorize(
                ORDER_ID, "customer-1", new BigDecimal("358.0000"), "USD");

        assertThat(result).isEqualTo(new AuthorizationResult.Authorized(PAYMENT_ID));
        JsonNode sent = json.readTree(PAYMENT.onlyRequest().body());
        assertThat(sent.properties()).hasSize(6);
        assertThat(sent.path("orderId").asText()).isEqualTo(ORDER_ID.toString());
        assertThat(sent.path("customerId").asText()).isEqualTo("customer-1");
        assertThat(sent.path("amount").isNumber()).isTrue();
        assertThat(sent.path("amount").decimalValue()).isEqualByComparingTo("358");
        assertThat(sent.path("currency").asText()).isEqualTo("USD");
        assertThat(sent.path("methodType").asText()).isEqualTo("CARD");
        assertThat(sent.path("idempotencyKey").asText()).isEqualTo(ORDER_ID + "-auth");
    }

    /** The status is the whole answer, so an unreadable body does not undo it. */
    @ParameterizedTest
    @ValueSource(strings = {"CLEAR_CART", "COMMIT", "RELEASE", "CAPTURE", "VOID"})
    void anySuccessIsEnoughForACallThatReturnsNothing(Call call) {
        call.stub.replyWith(StubServer.json(200, "not json"));
        assertThat(call.on(clients)).isEqualTo("done");

        call.stub.replyWith(StubServer.json(204, ""));
        assertThat(call.on(clients)).isEqualTo("done");
    }

    // --------------------------------------------------------------------- no

    @Test
    void anAddressThatIsNotTheirsIsEmpty() {
        CUSTOMER.replyWith(StubServer.error(404, "Address not found: " + ADDRESS_ID));

        assertThat(clients.customer().findAddress(CUSTOMER_TOKEN, ADDRESS_ID)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {409, 404})
    void aReservationThatIsRefusedSaysWhy(int status) {
        INVENTORY.replyWith(StubServer.error(status, "Only 1 of SKU-1 left"));

        assertThat(clients.inventory().reserve(ORDER_ID, "SKU-1", 2))
                .isEqualTo(new ReservationResult.Refused("Only 1 of SKU-1 left"));
    }

    @Test
    void aDeclinedPaymentSaysWhy() {
        PAYMENT.replyWith(StubServer.error(402, "Payment declined: insufficient_funds"));

        assertThat(authorize()).isEqualTo(
                new AuthorizationResult.Declined("Payment declined: insufficient_funds"));
    }

    /**
     * The status decides. Treating these as "unknown" would hide a plain refusal. Only
     * payment's reason reaches the customer, so only that one names no service.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "<html>", "null", "[]", "{}", "{\"message\":null}", "{\"message\":\" \"}"})
    void aNoWithAnUnreadableBodyIsStillANo(String body) {
        CUSTOMER.replyWith(StubServer.json(404, body));
        INVENTORY.replyWith(StubServer.json(409, body));
        PAYMENT.replyWith(StubServer.json(402, body));

        assertThat(clients.customer().findAddress(CUSTOMER_TOKEN, ADDRESS_ID))
                .isEqualTo(Optional.empty());
        assertThat(clients.inventory().reserve(ORDER_ID, "SKU-1", 2)).isEqualTo(
                new ReservationResult.Refused("no reason given by inventory-service"));
        assertThat(authorize()).isEqualTo(
                new AuthorizationResult.Declined("Payment declined"));
    }

    @Test
    void aNoWhoseBodyNeverFinishesIsStillANo() {
        PAYMENT.replyWith(PAYMENT.stallAfter(402));

        assertThat(authorize()).isEqualTo(
                new AuthorizationResult.Declined("Payment declined"));
    }

    // --------------------------------------------------------- correlation id

    /** Through a real request, so the id takes the path it takes in production. */
    @ParameterizedTest
    @EnumSource(Call.class)
    void theRequestsCorrelationIdIsPassedOn(Call call) throws Exception {
        call.stub.replyWith(StubServer.json(200, call.success));
        String correlationId = "checkout-" + call;

        mockMvc.perform(get("/test/call/" + call).with(jwt())
                        .header("X-Correlation-Id", correlationId))
                .andExpect(status().isOk());

        assertThat(call.stub.onlyRequest().header("X-Correlation-Id")).isEqualTo(correlationId);
    }

    @Test
    void aCallOutsideARequestStillHasACorrelationId() {
        CART.replyWith(StubServer.json(200, CART_BODY));

        clients.cart().clear(CUSTOMER_TOKEN);

        assertThat(UUID.fromString(CART.onlyRequest().header("X-Correlation-Id"))).isNotNull();
    }

    private AuthorizationResult authorize() {
        return clients.payment().authorize(
                ORDER_ID, "customer-1", new BigDecimal("358.0000"), "USD");
    }

    /** Makes one call per request, where checkout makes several. */
    @RestController
    static class CallingController {

        private final Clients clients;

        CallingController(CartClient cart, CustomerClient customer, InventoryClient inventory,
                          PaymentClient payment) {
            this.clients = new Clients(cart, customer, inventory, payment);
        }

        @GetMapping("/test/call/{call}")
        void call(@PathVariable Call call) {
            call.on(clients);
        }
    }
}
