package com.ecommerce.order.acceptance;

import com.ecommerce.order.acceptance.Neighbours.CartLine;
import com.ecommerce.order.acceptance.Neighbours.Operation;
import com.ecommerce.order.acceptance.Neighbours.Reply;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.ecommerce.order.acceptance.Neighbours.Operation.AUTHORIZE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.CLEAR_CART;
import static com.ecommerce.order.acceptance.Neighbours.Operation.FIND_ADDRESS;
import static com.ecommerce.order.acceptance.Neighbours.Operation.RESERVE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.VALIDATE_CART;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Acceptance test 3: every refusal before an order exists, each with nothing saved, reserved
 * or charged, and the limits from both sides.
 *
 * <p><strong>Verified by breaking it:</strong> see the table in docs/services/order-service.md.
 */
class CheckoutRefusalAcceptanceTest extends AcceptanceTestBase {

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"addressId\":null}", "{\"addressId\":\"nope\"}", "not json", ""})
    void acceptance3_aBadRequestBodyIs400(String body) throws Exception {
        send(checkout(body), customer(ADA)).expectError(400);

        assertNothingHappened();
    }

    static Stream<String> unusableEmails() {
        return Stream.of(null, "", "   ", "a".repeat(309) + "@example.com");
    }

    /** The cart is down too, so asking it first would give a 503: this check comes earlier. */
    @ParameterizedTest
    @MethodSource("unusableEmails")
    void acceptance3_aTokenWithoutAUsableEmailIs422(String email) throws Exception {
        NEIGHBOURS.answer(VALIDATE_CART, 1, Neighbours.drop());

        send(checkout(), caller(ADA, email, "CUSTOMER")).expectError(422);

        assertNothingHappened();
    }

    @Test
    void acceptance3_anEmailOf320CharactersIsAccepted() throws Exception {
        send(checkout(), caller(ADA, "a".repeat(308) + "@example.com", "CUSTOMER")).expect(202);
    }

    @Test
    void acceptance3_anEmptyCartIs422() throws Exception {
        NEIGHBOURS.cartHolds();

        send(checkout(), customer(ADA)).expectError(422);

        assertNothingHappened();
    }

    /** The address is unknown as well: what changed in the cart has to be reported first. */
    @Test
    void acceptance3_aCartThatChangedIs422AndSaysWhatChanged() throws Exception {
        CartLine lamp = new CartLine("p-3", "SKU-3", "Lamp", "5.0000", 1);
        CartLine washer = new CartLine("p-4", "SKU-4", "Washer", "0.0050", 9);
        NEIGHBOURS.cartIsInvalid(
                List.of(Neighbours.unavailable(HEADPHONES),
                        Neighbours.priceChanged(lamp, "4.5000", "5.0000"),
                        Neighbours.priceChanged(washer, "0.0100", "0.0050")),
                HEADPHONES, CABLE, lamp, washer);

        Map<String, String> violations = violations(
                send(checkout(unknownAddress()), customer(ADA)).expectError(422));

        // No entry for the cable, which did not change.
        assertThat(violations).containsOnlyKeys("p-1", "p-3", "p-4");
        assertThat(violations.get("p-1")).isNotBlank().doesNotContain("null");
        assertThat(violations.get("p-3")).contains("4.50", "5.00");
        assertThat(violations.get("p-4")).contains("0.01", "0.005");
        assertNothingHappened();
    }

    /** Inventory's limit is ReserveRequest's {@code @Max(999)}. Also before the address. */
    @Test
    void acceptance3_moreThan999UnitsIs422ForEachSuchLine() throws Exception {
        NEIGHBOURS.cartHolds(quantity("p-1", 1000), quantity("p-2", 999), quantity("p-3", 5000));

        Map<String, String> violations = violations(
                send(checkout(unknownAddress()), customer(ADA)).expectError(422));

        assertThat(violations).containsOnlyKeys("p-1", "p-3");
        assertThat(violations.values()).allSatisfy(message -> assertThat(message).isNotBlank());
        assertNothingHappened();
    }

    /** Per line, not for the whole cart. */
    @Test
    void acceptance3_exactly999UnitsOnEachLineIsAccepted() throws Exception {
        NEIGHBOURS.cartHolds(quantity("p-1", 999), quantity("p-2", 999));

        placeOrder(ADA);
    }

    private static CartLine quantity(String productId, int quantity) {
        return new CartLine(productId, "SKU-" + productId, "Product " + productId, "2.0000", quantity);
    }

    @Test
    void acceptance3_anAddressThatIsNotTheirsIs422() throws Exception {
        send(checkout(unknownAddress()), customer(ADA)).expectError(422);

        assertThat(NEIGHBOURS.operations()).contains(FIND_ADDRESS);
        assertNothingHappened();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0000", "0.0050", "0.0099"})
    void acceptance3_aTotalBelowOneCentIs422(String price) throws Exception {
        NEIGHBOURS.cartHolds(new CartLine("p-1", "SKU-1", "Washer", price, 1));

        send(checkout(), customer(ADA)).expectError(422);

        assertNothingHappened();
    }

    /** The limit is on the total: neither line reaches a cent alone. */
    @Test
    void acceptance3_aTotalOfExactlyOneCentIsAccepted() throws Exception {
        NEIGHBOURS.cartHolds(new CartLine("p-1", "SKU-1", "Washer", "0.0050", 1),
                new CartLine("p-2", "SKU-2", "Nut", "0.0050", 1));

        placeOrder(ADA);
    }

    // -------------------------------------------------------------- no answer

    @ParameterizedTest
    @MethodSource("lookups")
    void acceptance3_noAnswerBeforeTheOrderExistsIs503(Operation lookup, Reply failure) throws Exception {
        // Twice, because the HTTP client may resend the GET by itself.
        NEIGHBOURS.answer(lookup, 1, failure);
        NEIGHBOURS.answer(lookup, 2, failure);

        send(checkout(), customer(ADA)).expectError(503);

        assertThat(NEIGHBOURS.operations()).contains(lookup);
        assertNothingHappened();
    }

    static Stream<Arguments> lookups() {
        // cart-service and customer-service answer a defect with common-web's 500.
        Reply broken = Neighbours.error(500, "Internal Server Error", "An unexpected error occurred");
        return Stream.of(VALIDATE_CART, FIND_ADDRESS).flatMap(lookup -> Stream.of(
                Arguments.of(lookup, Neighbours.drop()),
                Arguments.of(lookup, broken)));
    }

    // ----------------------------------------------------------------- shared

    private static String unknownAddress() {
        return "{\"addressId\":\"" + UUID.randomUUID() + "\"}";
    }

    private static Map<String, String> violations(Answer answer) {
        Map<String, String> violations = new HashMap<>();
        for (JsonNode violation : answer.json().path("violations")) {
            String previous = violations.put(
                    violation.path("field").asText(), violation.path("message").asText());
            assertThat(previous).as("one entry per product").isNull();
        }
        return violations;
    }

    private void assertNothingHappened() {
        assertNothingSaved();
        assertThat(NEIGHBOURS.operations()).doesNotContain(RESERVE, AUTHORIZE, CLEAR_CART);
    }
}
