package com.ecommerce.order.acceptance;

import com.ecommerce.order.acceptance.Neighbours.CartLine;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.ecommerce.order.acceptance.Neighbours.Operation.AUTHORIZE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Who may order and read, and what they see: acceptance tests 9, 10 and 11.
 *
 * <p><strong>Verified by breaking it:</strong> see the table in docs/services/order-service.md.
 */
class OrderReadingAcceptanceTest extends AcceptanceTestBase {

    private static final String[][] WITHOUT_CUSTOMER = {{}, {"ADMIN"}};

    // --------------------------------------------------------------------- 9

    /** Passed before the slice was built: SecurityConfig already guards every path. */
    @Test
    void acceptance9_withoutATokenEverythingIs401() throws Exception {
        mockMvc.perform(checkout()).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/orders/{id}", UUID.randomUUID())).andExpect(status().isUnauthorized());

        assertThat(NEIGHBOURS.calls()).isEmpty();
    }

    @Test
    void acceptance9_orderingWithoutTheCustomerRoleIs403() throws Exception {
        for (String[] roles : WITHOUT_CUSTOMER) {
            send(checkout(), caller(ADA, EMAIL, roles)).expectError(403);
        }
        assertThat(NEIGHBOURS.calls()).isEmpty();
        assertNothingSaved();
    }

    @Test
    void acceptance9_listingWithoutTheCustomerRoleIs403() throws Exception {
        for (String[] roles : WITHOUT_CUSTOMER) {
            send(get("/api/orders"), caller(ADA, EMAIL, roles)).expectError(403);
        }
    }

    /** Their own order, so the ownership check cannot be what refuses it. */
    @Test
    void acceptance9_readingTheirOwnOrderWithoutTheCustomerRoleIs403() throws Exception {
        String id = placeOrder(ADA).id();

        for (String[] roles : WITHOUT_CUSTOMER) {
            send(get("/api/orders/{id}", id), caller(ADA, EMAIL, roles)).expectError(403);
        }
    }

    // -------------------------------------------------------------------- 10

    @Test
    void acceptance10_anotherCustomersOrderIs403() throws Exception {
        Answer placed = placeOrder(ADA);

        Answer refused = send(get("/api/orders/{id}", placed.id()), customer(GRACE)).expectError(403);

        assertThat(refused.body()).doesNotContain(
                placed.json().path("orderNumber").asText(), "Ada Lovelace");
    }

    @Test
    void acceptance10_anAdminMayReadAnotherCustomersOrder() throws Exception {
        Answer placed = placeOrder(ADA);

        Answer seen = send(get("/api/orders/{id}", placed.id()), admin()).expect(200);

        assertSameJson(seen.json(), placed.json());
    }

    @Test
    void acceptance10_anUnknownOrderIs404() throws Exception {
        send(get("/api/orders/{id}", UUID.randomUUID()), customer(ADA)).expectError(404);
    }

    @Test
    void acceptance10_aMalformedIdIs400() throws Exception {
        send(get("/api/orders/{id}", "not-a-uuid"), customer(ADA)).expectError(400);
    }

    // -------------------------------------------------------------------- 11

    @Test
    void acceptance11_theListHoldsOnlyTheCallersOrdersNewestFirst() throws Exception {
        NEIGHBOURS.answer(AUTHORIZE, 1, Neighbours.declined());
        Answer cancelled = placeOrder(ADA);
        placeOrder(GRACE);
        NEIGHBOURS.cartHolds(new CartLine("p-9", "SKU-9", "Mug", "12.5000", 4));
        Answer confirmed = placeOrder(ADA);

        JsonNode page = list(customer(ADA), "");

        assertThat(ids(page)).containsExactly(confirmed.id(), cancelled.id());
        assertPage(page, 0, 20, 2, 1);

        JsonNode newest = page.path("content").get(0);
        assertThat(newest.path("orderNumber").asText())
                .isNotBlank().isEqualTo(confirmed.json().path("orderNumber").asText());
        assertThat(newest.path("status").asText()).isEqualTo("CONFIRMED");
        assertMoney(newest, "total", "50");
        assertThat(newest.path("currency").asText()).isEqualTo("USD");
        assertThat(newest.path("itemCount").asInt()).isEqualTo(4);
        assertThat(newest.path("placedAt").asText())
                .isNotBlank().isEqualTo(confirmed.json().path("placedAt").asText());

        // Units, not lines.
        JsonNode older = page.path("content").get(1);
        assertThat(older.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(older.path("itemCount").asInt()).isEqualTo(5);
    }

    @Test
    void acceptance11_anAdminsListHoldsOnlyTheirOwnOrders() throws Exception {
        placeOrder(ADA);
        String own = send(checkout(), admin()).expect(202).id();

        assertThat(ids(list(admin(), ""))).containsExactly(own);
    }

    @Test
    void acceptance11_theListIsPaged() throws Exception {
        List<String> newestFirst = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            newestFirst.addFirst(placeOrder(ADA).id());
        }

        JsonNode first = list(customer(ADA), "?page=0&size=2");
        assertThat(ids(first)).containsExactlyElementsOf(newestFirst.subList(0, 2));
        assertPage(first, 0, 2, 3, 2);

        JsonNode second = list(customer(ADA), "?page=1&size=2");
        assertThat(ids(second)).containsExactly(newestFirst.get(2));
        assertPage(second, 1, 2, 3, 2);
    }

    /** By the time placed, and by id only between equals. SQL, because time is not ours. */
    @Test
    void acceptance11_newestMeansTheTimePlacedAndThenTheId() throws Exception {
        String first = placeOrder(ADA).id();
        String second = placeOrder(ADA).id();
        String third = placeOrder(ADA).id();

        jdbc.update("UPDATE orders SET placed_at = TIMESTAMP '2026-01-02 00:00:00'");
        assertThat(ids(list(customer(ADA), ""))).containsExactly(third, second, first);

        jdbc.update("UPDATE orders SET placed_at = TIMESTAMP '2026-01-03 00:00:00' WHERE public_id = ?",
                first);
        assertThat(ids(list(customer(ADA), ""))).containsExactly(first, third, second);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "101", "-1"})
    void acceptance11_aSizeOutsideTheLimitsIs400(String size) throws Exception {
        send(get("/api/orders?size=" + size), customer(ADA)).expectError(400);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "100"})
    void acceptance11_aSizeAtTheLimitsIsAccepted(String size) throws Exception {
        assertThat(list(customer(ADA), "?size=" + size).path("size").asText()).isEqualTo(size);
    }

    // ----------------------------------------------------------------- shared

    private static RequestPostProcessor admin() {
        return caller(GRACE, "grace@example.com", "CUSTOMER", "ADMIN");
    }

    private JsonNode list(RequestPostProcessor caller, String query) throws Exception {
        return send(get("/api/orders" + query), caller).expect(200).json();
    }

    private static List<String> ids(JsonNode page) {
        List<String> ids = new ArrayList<>();
        page.path("content").forEach(order -> ids.add(order.path("id").asText()));
        return ids;
    }

    /** common-web's {@code PagedResponse}. */
    private static void assertPage(JsonNode page, int number, int size, int elements, int pages) {
        assertThat(page.path("page").asInt(-1)).isEqualTo(number);
        assertThat(page.path("size").asInt()).isEqualTo(size);
        assertThat(page.path("totalElements").asInt()).isEqualTo(elements);
        assertThat(page.path("totalPages").asInt()).isEqualTo(pages);
        assertThat(page.path("first").asBoolean()).isEqualTo(number == 0);
        assertThat(page.path("last").asBoolean()).isEqualTo(number == pages - 1);
    }
}
