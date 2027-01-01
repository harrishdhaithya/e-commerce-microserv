package com.ecommerce.cart.acceptance;

import com.ecommerce.cart.api.CartController;
import com.ecommerce.cart.domain.Cart;
import com.ecommerce.cart.repository.CartRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Duration;

import static com.ecommerce.cart.acceptance.UnavailableProductAcceptanceTest.expectCatalogOutage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The timeout case of acceptance test 10 in docs/briefs/03-unavailable-products.md.
 *
 * <p>Separate because it keeps the test profile's 250ms timeout. The catalog does send a
 * complete, active product, but late: a client that waited for it would succeed, and
 * these tests would fail.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CatalogTimeoutAcceptanceTest {

    private static final String LAPTOP = "a1b2c3d4-0001-4e5f-8a9b-000000000001";
    private static final String SHOPPER = "timeout-shopper";
    private static final long TOO_LATE_MILLIS = 2_000;

    private static final StubCatalog CATALOG = new StubCatalog();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CartRepository carts;

    @DynamicPropertySource
    static void catalog(DynamicPropertyRegistry registry) {
        registry.add("cart.catalog-base-url", CATALOG::url);
    }

    @BeforeEach
    void setUp() {
        carts.deleteAll();
        CATALOG.reset();
        CATALOG.answer(LAPTOP, StubCatalog.after(TOO_LATE_MILLIS, StubCatalog.json(200,
                StubCatalog.product(LAPTOP, "LAP-0001", "Meridian 14 Ultrabook",
                        "1499.0000", true))));
    }

    @AfterAll
    static void stopCatalog() {
        CATALOG.close();
    }

    @Test
    void addingWhenTheCatalogIsTooSlowIsAnOutage() throws Exception {
        expectCatalogOutage(mockMvc.perform(post("/api/cart/items")
                .header(CartController.CART_TOKEN_HEADER, SHOPPER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"productId\":\"%s\",\"quantity\":1}".formatted(LAPTOP))));

        expectTheRequestReachedTheCatalog();
    }

    @Test
    void validatingWhenTheCatalogIsTooSlowIsAnOutage() throws Exception {
        // Saved directly: adding through the API would need an answer within 250ms.
        Cart cart = Cart.forAnonymous(SHOPPER, Duration.ofMinutes(5));
        cart.addItem(LAPTOP, "LAP-0001", "Meridian 14 Ultrabook",
                new BigDecimal("1499.0000"), null, 1);
        carts.save(cart);

        expectCatalogOutage(mockMvc.perform(post("/api/cart/validate")
                .header(CartController.CART_TOKEN_HEADER, SHOPPER)));

        expectTheRequestReachedTheCatalog();
    }

    /**
     * Waits, because the client gives up on its own clock: on a slow machine that can be
     * before the stub's thread has recorded the request.
     */
    private static void expectTheRequestReachedTheCatalog() {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(CATALOG.requests()).contains("GET /api/products/" + LAPTOP));
    }
}
