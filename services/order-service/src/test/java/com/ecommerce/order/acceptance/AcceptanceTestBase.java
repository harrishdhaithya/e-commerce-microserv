package com.ecommerce.order.acceptance;

import com.ecommerce.common.web.security.KeycloakRealmRoleConverter;
import com.ecommerce.order.OrderFixtures;
import com.ecommerce.order.acceptance.Neighbours.CartLine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NumericNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Acceptance tests of docs/briefs/04-checkout.md, written from the brief before the code.
 *
 * <p>The whole of order-service, with real clients, against {@link Neighbours}. Nothing here
 * names a class of the checkout, so nothing here can share a mistake with it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class AcceptanceTestBase {

    static final Neighbours NEIGHBOURS = new Neighbours();

    static final String ADA = "aaaaaaaa-0000-4000-8000-000000000001";
    static final String GRACE = "bbbbbbbb-0000-4000-8000-000000000002";
    static final String EMAIL = "ada@example.com";

    static final UUID ADDRESS_ID = UUID.fromString("0b6f3c1e-5d0a-4a55-9a3f-0d5b8f6f0002");

    /** customer-service: api/dto/AddressResponse, with every optional field filled. */
    static final String ADDRESS = """
            {"id":"%s","label":"Home","recipientName":"Ada Lovelace","line1":"12 Analytical Way",
             "line2":"Flat 3","city":"London","region":"Greater London","postalCode":"N1 9GU",
             "countryCode":"GB","phone":"+44 20 0000 0000","defaultShipping":true,
             "defaultBilling":false}""".formatted(ADDRESS_ID);

    /** The quantities and the sub-cent price make a total that no shortcut arrives at. */
    static final CartLine HEADPHONES = new CartLine("p-1", "SKU-1", "Headphones", "179.0000", 2);
    static final CartLine CABLE = new CartLine("p-2", "SKU-2", "Braided cable", "24.5050", 3);
    static final String TOTAL = "431.515";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    JdbcTemplate jdbc;

    @DynamicPropertySource
    static void pointAtTheNeighbours(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.client.provider.keycloak.token-uri", NEIGHBOURS::tokenUri);
        registry.add("order.cart-base-url", NEIGHBOURS::cartUrl);
        registry.add("order.customer-base-url", NEIGHBOURS::customerUrl);
        registry.add("order.inventory-base-url", NEIGHBOURS::inventoryUrl);
        registry.add("order.payment-base-url", NEIGHBOURS::paymentUrl);
    }

    @BeforeEach
    void startClean() {
        OrderFixtures.deleteAll(jdbc);
        NEIGHBOURS.reset();
        NEIGHBOURS.cartHolds(HEADPHONES, CABLE);
        NEIGHBOURS.addressExists(ADDRESS_ID, ADDRESS);
    }

    /** Other test classes share this in-memory database. */
    @AfterEach
    void leaveClean() {
        NEIGHBOURS.reset();
        OrderFixtures.deleteAll(jdbc);
    }

    // ---------------------------------------------------------------- callers

    static RequestPostProcessor customer(String subject) {
        return caller(subject, EMAIL, "CUSTOMER");
    }

    /**
     * Roles go through the real converter. Each customer's token differs, and the stubs
     * accept only a customer's token where a customer's token belongs.
     */
    static RequestPostProcessor caller(String subject, String email, String... roles) {
        return jwt().jwt(token -> {
            token.tokenValue(Neighbours.CUSTOMER_TOKEN_PREFIX + subject)
                    .subject(subject)
                    .claim("realm_access", Map.of("roles", List.of(roles)));
            if (email != null) {
                token.claim("email", email);
            }
        }).authorities(new KeycloakRealmRoleConverter());
    }

    // --------------------------------------------------------------- requests

    static MockHttpServletRequestBuilder checkout() {
        return checkout("{\"addressId\":\"" + ADDRESS_ID + "\"}");
    }

    static MockHttpServletRequestBuilder checkout(String body) {
        return post("/api/orders").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    record Answer(int status, String body, MockHttpServletResponse raw) {

        JsonNode json() {
            return Neighbours.parse(body);
        }

        String id() {
            return json().path("id").asText();
        }

        Answer expect(int expected) {
            assertThat(status).as("status, with body %s", body).isEqualTo(expected);
            return this;
        }

        /** common-web's {@code ApiError}, and nothing that quotes our internals. */
        Answer expectError(int expected) {
            expect(expected);
            assertThat(json().path("status").asInt()).isEqualTo(expected);
            assertThat(json().path("message").asText()).isNotBlank();
            assertThat(json().path("path").asText()).startsWith("/api/orders");
            assertThat(json().path("violations").isArray()).isTrue();
            assertThat(body).doesNotContain("com.ecommerce", "java.", "Exception",
                    "cart-service", "customer-service", "inventory-service", "payment-service");
            return this;
        }
    }

    Answer send(MockHttpServletRequestBuilder request, RequestPostProcessor caller) throws Exception {
        MockHttpServletResponse response =
                mockMvc.perform(request.with(caller)).andReturn().getResponse();
        return new Answer(response.getStatus(),
                response.getContentAsString(StandardCharsets.UTF_8), response);
    }

    Answer placeOrder(String subject) throws Exception {
        return send(checkout(), customer(subject)).expect(202);
    }

    Answer read(String orderId) throws Exception {
        return send(get("/api/orders/{id}", orderId), customer(ADA)).expect(200);
    }

    // ------------------------------------------------------------- assertions

    void assertNothingSaved() {
        assertThat(rows("orders")).as("orders saved").isZero();
        assertThat(rows("order_items")).as("order lines saved").isZero();
        assertThat(rows("order_events")).as("order events saved").isZero();
    }

    int rows(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    /** {@code STATUS/EVENT_TYPE} of each entry, in the order returned. */
    static List<String> timeline(JsonNode order) {
        List<String> entries = new ArrayList<>();
        for (JsonNode entry : order.path("timeline")) {
            assertThat(entry.path("occurredAt").asText()).isNotBlank();
            entries.add(entry.path("status").asText() + "/" + entry.path("eventType").asText());
        }
        return entries;
    }

    static void assertMoney(JsonNode node, String field, String expected) {
        assertThat(node.path(field).isNumber()).as("%s is a number in %s", field, node).isTrue();
        assertThat(node.path(field).decimalValue()).as(field).isEqualByComparingTo(expected);
    }

    /** Equal field by field. Numbers by value, because {@code 0} and {@code 0.0000} are one. */
    static void assertSameJson(JsonNode actual, JsonNode expected) {
        boolean same = expected.equals((left, right) -> {
            if (left instanceof NumericNode && right instanceof NumericNode) {
                return left.decimalValue().compareTo(right.decimalValue());
            }
            return left.equals(right) ? 0 : 1;
        }, actual);
        assertThat(same).as("expected%n%s%nbut got%n%s", expected, actual).isTrue();
    }
}
