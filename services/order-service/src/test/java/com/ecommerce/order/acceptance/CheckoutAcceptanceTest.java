package com.ecommerce.order.acceptance;

import com.ecommerce.order.acceptance.Neighbours.Call;
import com.ecommerce.order.acceptance.Neighbours.CartLine;
import com.ecommerce.order.acceptance.Neighbours.Reply;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static com.ecommerce.order.acceptance.Neighbours.Operation.AUTHORIZE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.CAPTURE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.CLEAR_CART;
import static com.ecommerce.order.acceptance.Neighbours.Operation.COMMIT;
import static com.ecommerce.order.acceptance.Neighbours.Operation.FIND_ADDRESS;
import static com.ecommerce.order.acceptance.Neighbours.Operation.RELEASE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.RESERVE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.VALIDATE_CART;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checkout that ends in an order: acceptance tests 1, 2, 4, 5, 8, 12 and 13.
 *
 * <p><strong>Verified by breaking it:</strong> see the table in docs/services/order-service.md.
 */
class CheckoutAcceptanceTest extends AcceptanceTestBase {

    // ------------------------------------------------------------------ 1, 2

    @Test
    void acceptance1_aCartBecomesAConfirmedOrderInTheAgreedOrder() throws Exception {
        Answer placed = placeOrder(ADA);

        assertThat(NEIGHBOURS.operations()).containsExactly(
                VALIDATE_CART, FIND_ADDRESS, RESERVE, RESERVE, AUTHORIZE, COMMIT, COMMIT, CAPTURE,
                CLEAR_CART);

        JsonNode order = placed.json();
        assertThat(placed.raw().getHeader("Location")).isEqualTo("/api/orders/" + placed.id());
        assertThat(order.path("status").asText()).isEqualTo("CONFIRMED");
        assertThat(order.path("reason").isNull()).as("reason is present and null").isTrue();
        assertThat(order.path("orderNumber").asText()).matches("ORD-\\d{4}-[A-Z2-9]{8}");
        assertThat(timeline(order)).containsExactly(
                "PENDING/ORDER_PLACED", "STOCK_RESERVED/STOCK_RESERVED",
                "PAID/PAYMENT_AUTHORIZED", "CONFIRMED/RESERVATION_COMMITTED");

        // Each line, in cart order, for this order.
        List<JsonNode> reserved = NEIGHBOURS.calls(RESERVE).stream().map(Call::json).toList();
        assertThat(reserved).extracting(body -> body.path("sku").asText())
                .containsExactly("SKU-1", "SKU-2");
        assertThat(reserved).extracting(body -> body.path("quantity").asInt()).containsExactly(2, 3);
        assertThat(reserved).extracting(body -> body.path("orderId").asText())
                .containsOnly(placed.id());

        JsonNode authorized = NEIGHBOURS.calls(AUTHORIZE).getFirst().json();
        assertThat(authorized.path("orderId").asText()).isEqualTo(placed.id());
        assertThat(authorized.path("customerId").asText()).isEqualTo(ADA);
        assertThat(authorized.path("currency").asText()).isEqualTo("USD");
        assertMoney(authorized, "amount", TOTAL);

        // Both reservations, not one of them twice. The brief leaves their order open.
        assertThat(NEIGHBOURS.calls(COMMIT)).extracting(Call::idInPath).containsExactlyInAnyOrder(
                NEIGHBOURS.reservationFor("SKU-1"), NEIGHBOURS.reservationFor("SKU-2"));

        assertSameJson(read(placed.id()).json(), order);
    }

    @Test
    void acceptance2_theOrderKeepsCopiesAndReadingItCallsNobody() throws Exception {
        String id = placeOrder(ADA).id();

        // Everything changes elsewhere, and then nobody answers at all.
        NEIGHBOURS.cartHolds(new CartLine("p-1", "SKU-1", "Renamed", "1.0000", 1));
        NEIGHBOURS.addressExists(ADDRESS_ID, ADDRESS.replace("London", "Paris"));
        NEIGHBOURS.forgetCalls();
        for (var operation : Neighbours.Operation.values()) {
            NEIGHBOURS.answer(operation, 1, Neighbours.drop());
        }

        JsonNode order = read(id).json();

        assertThat(NEIGHBOURS.calls()).isEmpty();
        assertThat(order.path("id").asText()).isEqualTo(id);
        assertThat(order.path("currency").asText()).isEqualTo("USD");
        assertMoney(order, "subtotal", TOTAL);
        assertMoney(order, "shippingCost", "0");
        assertMoney(order, "taxAmount", "0");
        assertMoney(order, "total", TOTAL);
        assertThat(order.path("placedAt").asText()).isNotBlank();

        assertThat(order.path("items")).hasSize(2);
        assertLine(order.path("items").get(0), HEADPHONES, "358");
        assertLine(order.path("items").get(1), CABLE, "73.515");

        assertSameJson(order.path("shippingAddress"), Neighbours.parse("""
                {"recipientName":"Ada Lovelace","line1":"12 Analytical Way","line2":"Flat 3",
                 "city":"London","region":"Greater London","postalCode":"N1 9GU","countryCode":"GB"}"""));

        // Not in the response, so read where the schema promises it.
        assertThat(jdbc.queryForObject("SELECT customer_email FROM orders WHERE public_id = ?",
                String.class, id)).isEqualTo(EMAIL);
    }

    private static void assertLine(JsonNode item, CartLine line, String lineTotal) {
        assertThat(item.path("productId").asText()).isEqualTo(line.productId());
        assertThat(item.path("sku").asText()).isEqualTo(line.sku());
        assertThat(item.path("productName").asText()).isEqualTo(line.name());
        assertThat(item.path("quantity").asInt()).isEqualTo(line.quantity());
        assertMoney(item, "unitPrice", line.unitPrice());
        assertMoney(item, "lineTotal", lineTotal);
    }

    // ------------------------------------------------------------------ 4, 5

    @Test
    void acceptance4_aRefusedLineReleasesTheOthersAndCancels() throws Exception {
        NEIGHBOURS.answer(RESERVE, 2, Neighbours.insufficientStock("SKU-2"));

        Answer placed = placeOrder(ADA);

        assertThat(NEIGHBOURS.operations()).containsExactly(
                VALIDATE_CART, FIND_ADDRESS, RESERVE, RESERVE, RELEASE);
        assertThat(NEIGHBOURS.calls(RELEASE)).extracting(Call::idInPath)
                .containsExactly(NEIGHBOURS.reservationFor("SKU-1"));
        assertCancelled(placed, "Not enough stock for Braided cable",
                "PENDING/ORDER_PLACED", "CANCELLED/STOCK_REJECTED");
        // Inventory's wording counts somebody else's stock. It is for the log.
        assertThat(placed.body()).doesNotContain("Insufficient stock", "available 1");
    }

    @Test
    void acceptance5_aDeclinedPaymentReleasesEveryLineAndCancels() throws Exception {
        NEIGHBOURS.answer(AUTHORIZE, 1, Neighbours.declined());

        Answer placed = placeOrder(ADA);

        assertThat(NEIGHBOURS.operations()).containsExactly(
                VALIDATE_CART, FIND_ADDRESS, RESERVE, RESERVE, AUTHORIZE, RELEASE, RELEASE);
        assertThat(NEIGHBOURS.calls(RELEASE)).extracting(Call::idInPath).containsExactlyInAnyOrder(
                NEIGHBOURS.reservationFor("SKU-1"), NEIGHBOURS.reservationFor("SKU-2"));
        assertCancelled(placed, "Payment declined: Insufficient funds",
                "PENDING/ORDER_PLACED", "STOCK_RESERVED/STOCK_RESERVED", "CANCELLED/PAYMENT_FAILED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<html>Payment Required</html>", "{\"message\":null}"})
    void acceptance5_aDeclineNobodyCanReadStillHasAPlainReason(String body) throws Exception {
        NEIGHBOURS.answer(AUTHORIZE, 1, Neighbours.json(402, body));

        assertCancelled(placeOrder(ADA), "Payment declined",
                "PENDING/ORDER_PLACED", "STOCK_RESERVED/STOCK_RESERVED", "CANCELLED/PAYMENT_FAILED");
    }

    /** Checked in the answer and again in what was stored. */
    private void assertCancelled(Answer placed, String reason, String... timeline) throws Exception {
        assertThat(placed.raw().getHeader("Location")).isEqualTo("/api/orders/" + placed.id());
        assertThat(placed.json().path("status").asText()).isEqualTo("CANCELLED");
        assertThat(placed.json().path("reason").asText()).isEqualTo(reason);
        assertThat(timeline(placed.json())).containsExactly(timeline);
        assertSameJson(read(placed.id()).json(), placed.json());
    }

    // --------------------------------------------------------------------- 8

    static Stream<Named<Reply>> waysNotToEmptyACart() {
        return Stream.of(
                Named.of("connection dropped", Neighbours.drop()),
                Named.of("500", Neighbours.error(500, "Internal Server Error", "An unexpected error occurred")),
                Named.of("rejected with 401", Neighbours.json(401, "")));
    }

    @ParameterizedTest
    @MethodSource("waysNotToEmptyACart")
    void acceptance8_aCartThatCannotBeEmptiedDoesNotUndoTheOrder(Reply failure) throws Exception {
        NEIGHBOURS.answer(CLEAR_CART, 1, failure);

        Answer placed = placeOrder(ADA);

        assertThat(NEIGHBOURS.calls(CLEAR_CART)).as("attempts to empty the cart").hasSize(1);
        assertThat(placed.json().path("status").asText()).isEqualTo("CONFIRMED");
        assertThat(read(placed.id()).json().path("status").asText()).isEqualTo("CONFIRMED");
    }

    /**
     * The stub's thread has its own connection, so it sees only what has been committed. This
     * is what catches emptying the cart inside the transaction and swallowing the failure,
     * which the test above cannot.
     */
    @Test
    void acceptance8_theOrderIsCommittedBeforeTheCartIsEmptied() throws Exception {
        List<String> visible = new CopyOnWriteArrayList<>();
        NEIGHBOURS.whenReceived(CLEAR_CART, () -> visible.addAll(
                jdbc.queryForList("SELECT status FROM orders", String.class)));

        placeOrder(ADA);

        assertThat(NEIGHBOURS.calls(CLEAR_CART)).hasSize(1);
        assertThat(visible).as("committed orders when the cart was emptied").containsExactly("CONFIRMED");
    }

    // -------------------------------------------------------------------- 12

    /**
     * The name does not fit {@code order_items.product_name}. The brief gives no status for
     * this, so none is asserted. The first order is there because, without it, a service that
     * never reserves anything would pass.
     */
    @Test
    void acceptance12_anOrderThatCannotBeInsertedReservesNothing() throws Exception {
        placeOrder(ADA);
        NEIGHBOURS.forgetCalls();
        NEIGHBOURS.cartHolds(HEADPHONES, new CartLine("p-2", "SKU-2", "x".repeat(201), "24.5050", 3));

        Answer refused = send(checkout(), customer(ADA));

        assertThat(refused.status()).isGreaterThanOrEqualTo(400);
        assertThat(NEIGHBOURS.operations())
                .contains(VALIDATE_CART)
                .doesNotContain(RESERVE, AUTHORIZE, CLEAR_CART);
        assertThat(rows("orders")).as("only the first order").isEqualTo(1);
    }

    // -------------------------------------------------------------------- 13

    @Test
    void acceptance13_aCorrelationIdOf36CharactersIsPassedOn() throws Exception {
        String inbound = "c".repeat(36);

        Answer placed = send(checkout().header("X-Correlation-Id", inbound), customer(ADA)).expect(202);

        assertEveryNeighbourReceived(placed, inbound);
    }

    @Test
    void acceptance13_aLongerCorrelationIdIsReplacedEverywhere() throws Exception {
        String inbound = "c".repeat(37);

        Answer placed = send(checkout().header("X-Correlation-Id", inbound), customer(ADA)).expect(202);

        String replacement = placed.raw().getHeader("X-Correlation-Id");
        assertThat(replacement).isNotBlank().hasSizeLessThanOrEqualTo(36);
        assertThat(inbound).as("replaced, not cut short").doesNotStartWith(replacement);
        assertEveryNeighbourReceived(placed, replacement);
    }

    private static void assertEveryNeighbourReceived(Answer placed, String correlationId) {
        assertThat(placed.raw().getHeader("X-Correlation-Id")).isEqualTo(correlationId);
        assertThat(NEIGHBOURS.operations())
                .contains(VALIDATE_CART, FIND_ADDRESS, RESERVE, COMMIT, AUTHORIZE, CAPTURE, CLEAR_CART);
        assertThat(NEIGHBOURS.calls()).extracting(Call::correlationId).containsOnly(correlationId);
    }
}
