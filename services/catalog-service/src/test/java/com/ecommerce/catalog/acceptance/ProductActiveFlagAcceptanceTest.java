package com.ecommerce.catalog.acceptance;

import com.ecommerce.catalog.domain.Category;
import com.ecommerce.catalog.repository.CategoryRepository;
import com.ecommerce.catalog.repository.ProductRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Acceptance tests 1 and 2 of docs/briefs/03-unavailable-products.md.
 *
 * <p>Products are created and discontinued through the API, so the flag is proved to
 * follow the operation an admin really performs rather than a field set by the test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProductActiveFlagAcceptanceTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private ProductRepository products;

    @Autowired
    private CategoryRepository categories;

    @BeforeEach
    void setUp() {
        products.deleteAll();
        categories.deleteAll();
        categories.save(new Category("Laptops", "laptops"));
    }

    // ---------------------------------------------------------- acceptance 1

    @Test
    void activeProductSaysSoById() throws Exception {
        String id = createProduct("ACC-1", "");

        mockMvc.perform(get("/api/products/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true));
    }

    @Test
    void activeProductsSaySoInTheList() throws Exception {
        createProduct("ACC-1", "");
        createProduct("ACC-2", "");

        mockMvc.perform(get("/api/products"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].active").value(contains(true, true)));
    }

    /** The contract says "everywhere it is returned", which includes the writes. */
    @Test
    void createAndUpdateResponsesCarryTheFlag() throws Exception {
        mockMvc.perform(post("/api/products").with(admin())
                        .contentType(MediaType.APPLICATION_JSON).content(body("ACC-1", "")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.active").value(true));

        String id = createProduct("ACC-2", "");
        mockMvc.perform(put("/api/products/{id}", id).with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("ACC-2", ",\"active\":false")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
    }

    // ---------------------------------------------------------- acceptance 2

    @Test
    void discontinuedProductStillAnswersByIdButIsNotActive() throws Exception {
        String id = createProduct("ACC-1", "");

        mockMvc.perform(delete("/api/products/{id}", id).with(admin()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/products/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.active").value(false));
    }

    // --------------------------------------------------------------- helpers

    private String createProduct(String sku, String extraFields) throws Exception {
        String response = mockMvc.perform(post("/api/products").with(admin())
                        .contentType(MediaType.APPLICATION_JSON).content(body(sku, extraFields)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asText();
    }

    private static String body(String sku, String extraFields) {
        return """
                {"sku":"%s","name":"Product %s","price":10.00,"categorySlug":"laptops"%s}
                """.formatted(sku, sku, extraFields);
    }

    private static RequestPostProcessor admin() {
        return jwt().jwt(b -> b.subject("sub-admin"))
                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }
}
