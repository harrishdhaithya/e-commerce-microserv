package com.ecommerce.cart.acceptance;

import com.ecommerce.cart.api.CartController;
import com.ecommerce.cart.repository.CartRepository;
import com.ecommerce.cart.service.CatalogClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Acceptance tests 3 to 10 of docs/briefs/03-unavailable-products.md.
 *
 * <p>The real {@code CatalogClient} talks to {@link StubCatalog} over HTTP.
 * {@code CartControllerTest} mocks the client, and its mock returned "no such product"
 * in a way the real client never could, so both bugs here looked tested.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UnavailableProductAcceptanceTest {

    private static final String LAPTOP = "a1b2c3d4-0001-4e5f-8a9b-000000000001";
    private static final String KEYBOARD = "a1b2c3d4-0005-4e5f-8a9b-000000000005";
    private static final String SHOPPER = "acceptance-shopper";

    private static final StubCatalog CATALOG = new StubCatalog();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private CartRepository carts;

    @DynamicPropertySource
    static void catalog(DynamicPropertyRegistry registry) {
        registry.add("cart.catalog-base-url", CATALOG::url);
        // Longer than the profile's 250ms, so a slow first call cannot look like an
        // outage. The timeout itself is CatalogTimeoutAcceptanceTest's.
        registry.add("cart.catalog-timeout", () -> "2s");
    }

    @BeforeEach
    void setUp() {
        carts.deleteAll();
        CATALOG.reset();
        CATALOG.answer(LAPTOP, onSale(laptop()));
        CATALOG.answer(KEYBOARD, onSale(keyboard()));
    }

    @AfterAll
    static void stopCatalog() {
        CATALOG.reset();
        CATALOG.close();
    }

    /** The two ways a product stops being for sale. The shopper sees no difference. */
    enum Gone {
        MISSING {
            @Override
            StubCatalog.Reply reply(String id, ObjectNode product) {
                return StubCatalog.notFound(id);
            }
        },
        DISCONTINUED {
            @Override
            StubCatalog.Reply reply(String id, ObjectNode product) {
                return StubCatalog.json(200, product.put("active", false));
            }
        };

        abstract StubCatalog.Reply reply(String id, ObjectNode product);
    }

    // --------------------------------------------------- acceptance 3 and 4

    @ParameterizedTest
    @EnumSource(Gone.class)
    void addingAProductNotForSaleIsNotFoundAndLeavesTheCartUnchanged(Gone gone) throws Exception {
        add(KEYBOARD).andExpect(status().isOk());
        JsonNode before = currentCart();
        CATALOG.answer(LAPTOP, gone.reply(LAPTOP, laptop()));

        add(LAPTOP)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        assertThat(currentCart()).isEqualTo(before);
        assertThat(before.get("items")).hasSize(1);
    }

    // --------------------------------------------------- acceptance 5 and 6

    @ParameterizedTest
    @EnumSource(Gone.class)
    void validatingReportsTheUnavailableProductAndKeepsTheLine(Gone gone) throws Exception {
        add(LAPTOP).andExpect(status().isOk());
        CATALOG.answer(LAPTOP, gone.reply(LAPTOP, laptop()));

        expectOnlyLaptopUnavailable(validate());

        assertThat(currentCart().get("items")).singleElement().satisfies(line -> {
            assertThat(line.get("productId").asText()).isEqualTo(LAPTOP);
            assertThat(line.get("quantity").asInt()).isEqualTo(1);
            assertThat(line.get("unitPrice").decimalValue()).isEqualByComparingTo("1499");
        });
    }

    // --------------------------------------------------------- acceptance 7

    /** Both orders: stopping at the unavailable line only hides the lines after it. */
    @ParameterizedTest
    @CsvSource({"MISSING,true", "MISSING,false", "DISCONTINUED,true", "DISCONTINUED,false"})
    void anUnavailableLineDoesNotHideAPriceChange(Gone gone, boolean unavailableFirst)
            throws Exception {
        add(unavailableFirst ? LAPTOP : KEYBOARD).andExpect(status().isOk());
        add(unavailableFirst ? KEYBOARD : LAPTOP).andExpect(status().isOk());
        CATALOG.answer(LAPTOP, gone.reply(LAPTOP, laptop()));
        CATALOG.answer(KEYBOARD, onSale(keyboard().put("price", 189)));

        validate()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.issues.length()").value(2))
                .andExpect(jsonPath("$.issues[?(@.type=='UNAVAILABLE')].productId")
                        .value(LAPTOP))
                .andExpect(jsonPath("$.issues[?(@.type=='PRICE_CHANGED')].productId")
                        .value(KEYBOARD))
                .andExpect(jsonPath("$.cart.items[*].productId")
                        .value(containsInAnyOrder(LAPTOP, KEYBOARD)));
    }

    // --------------------------------------------------------- acceptance 8

    @ParameterizedTest
    @EnumSource(Gone.class)
    void validatingAgainStillReportsTheProduct(Gone gone) throws Exception {
        add(LAPTOP).andExpect(status().isOk());
        CATALOG.answer(LAPTOP, gone.reply(LAPTOP, laptop()));

        expectOnlyLaptopUnavailable(validate());
        expectOnlyLaptopUnavailable(validate());
    }

    // --------------------------------------------------------- acceptance 9

    @ParameterizedTest
    @EnumSource(Gone.class)
    void aProductBackOnSaleValidatesCleanly(Gone gone) throws Exception {
        add(LAPTOP).andExpect(status().isOk());
        CATALOG.answer(LAPTOP, gone.reply(LAPTOP, laptop()));
        // Checked first: the clean answer below proves nothing unless it was refused.
        expectOnlyLaptopUnavailable(validate());

        CATALOG.answer(LAPTOP, onSale(laptop()));

        validate()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.issues.length()").value(0))
                .andExpect(jsonPath("$.cart.items.length()").value(1));
    }

    // -------------------------------------------------------- acceptance 10

    /** Every answer that says nothing about whether the product is for sale. */
    enum NoUsableAnswer {
        BAD_REQUEST(StubCatalog.error(400, "Invalid request")),
        UNAUTHORIZED(StubCatalog.error(401, "Authentication is required")),
        FORBIDDEN(StubCatalog.error(403, "You do not have permission")),
        TOO_MANY_REQUESTS(StubCatalog.error(429, "Slow down")),
        SERVER_ERROR(StubCatalog.error(500, "An unexpected error occurred")),
        SERVICE_UNAVAILABLE(StubCatalog.error(503, "Unavailable")),

        // Artificial, but only a complete product isolates the status check: with an
        // ordinary error body, the check for a missing id would hide its absence.
        CLIENT_ERROR_WITH_A_COMPLETE_PRODUCT(StubCatalog.json(400, laptop())),
        ANOTHER_2XX_WITH_A_COMPLETE_PRODUCT(StubCatalog.json(203, laptop())),

        // Both, because an HTTP client that follows redirects rejects the 302 by itself.
        // It hands the 300 over, so only that one reaches the cart's own status check.
        REDIRECT_WITHOUT_LOCATION(StubCatalog.emptyBody(302)),
        MULTIPLE_CHOICES_WITH_A_COMPLETE_PRODUCT(StubCatalog.json(300, laptop())),

        NO_CONTENT(StubCatalog.emptyBody(204)),
        EMPTY_BODY(StubCatalog.raw(200, "application/json", "")),
        JSON_NULL(StubCatalog.raw(200, "application/json", "null")),
        MALFORMED_JSON(StubCatalog.raw(200, "application/json", "{\"id\":")),
        NOT_JSON(StubCatalog.raw(200, "text/html", "<html>proxy page</html>")),

        ID_ABSENT(StubCatalog.json(200, without("id"))),
        ID_NULL(StubCatalog.json(200, laptop().putNull("id"))),
        PRICE_ABSENT(StubCatalog.json(200, without("price"))),
        PRICE_NULL(StubCatalog.json(200, laptop().putNull("price"))),
        ACTIVE_ABSENT(StubCatalog.json(200, without("active"))),
        ACTIVE_NULL(StubCatalog.json(200, laptop().putNull("active")));

        private final StubCatalog.Reply reply;

        NoUsableAnswer(StubCatalog.Reply reply) {
            this.reply = reply;
        }

        private static ObjectNode without(String field) {
            ObjectNode product = laptop();
            product.remove(field);
            return product;
        }
    }

    @ParameterizedTest
    @EnumSource(NoUsableAnswer.class)
    void addingWithoutAUsableAnswerIsAnOutage(NoUsableAnswer answer) throws Exception {
        add(KEYBOARD).andExpect(status().isOk());
        JsonNode before = currentCart();
        CATALOG.answer(LAPTOP, answer.reply);
        CATALOG.forgetRequests();

        expectCatalogOutage(add(LAPTOP));

        assertThat(CATALOG.requests()).contains("GET /api/products/" + LAPTOP);
        assertThat(currentCart()).isEqualTo(before);
    }

    @ParameterizedTest
    @EnumSource(NoUsableAnswer.class)
    void validatingWithoutAUsableAnswerIsAnOutage(NoUsableAnswer answer) throws Exception {
        add(LAPTOP).andExpect(status().isOk());
        JsonNode before = currentCart();
        CATALOG.answer(LAPTOP, answer.reply);
        CATALOG.forgetRequests();

        expectCatalogOutage(validate());

        assertThat(CATALOG.requests()).contains("GET /api/products/" + LAPTOP);
        assertThat(currentCart()).isEqualTo(before);
    }

    @Test
    void refusedConnectionIsAnOutageOnBothEndpoints() throws Exception {
        add(KEYBOARD).andExpect(status().isOk());
        CATALOG.close();

        expectCatalogOutage(add(LAPTOP));
        expectCatalogOutage(validate());
    }

    // --------------------------------------------------------------- helpers

    private ResultActions add(String productId) throws Exception {
        return mockMvc.perform(post("/api/cart/items")
                .header(CartController.CART_TOKEN_HEADER, SHOPPER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"productId\":\"%s\",\"quantity\":1}".formatted(productId)));
    }

    private ResultActions validate() throws Exception {
        return mockMvc.perform(post("/api/cart/validate")
                .header(CartController.CART_TOKEN_HEADER, SHOPPER));
    }

    private JsonNode currentCart() throws Exception {
        return json.readTree(mockMvc.perform(get("/api/cart")
                        .header(CartController.CART_TOKEN_HEADER, SHOPPER))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private static void expectOnlyLaptopUnavailable(ResultActions result) throws Exception {
        result.andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.issues.length()").value(1))
                .andExpect(jsonPath("$.issues[0].type").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.issues[0].productId").value(LAPTOP))
                .andExpect(jsonPath("$.issues[0].productName").value("Meridian 14 Ultrabook"))
                .andExpect(jsonPath("$.cart.items.length()").value(1))
                .andExpect(jsonPath("$.cart.items[0].productId").value(LAPTOP));
    }

    /**
     * The exception as well as the status: a null price or id also ends in a 500, through
     * a NullPointerException or a NOT NULL column, so the status alone proves nothing.
     */
    static void expectCatalogOutage(ResultActions result) throws Exception {
        MvcResult answer = result.andExpect(status().isInternalServerError()).andReturn();
        assertThat(answer.getResolvedException())
                .isInstanceOf(CatalogClient.CatalogUnavailableException.class);
    }

    private static StubCatalog.Reply onSale(ObjectNode product) {
        return StubCatalog.json(200, product);
    }

    private static ObjectNode laptop() {
        return StubCatalog.product(LAPTOP, "LAP-0001", "Meridian 14 Ultrabook", "1499.0000", true);
    }

    private static ObjectNode keyboard() {
        return StubCatalog.product(KEYBOARD, "KBD-0001", "Tactile 87", "179.0000", true);
    }
}
