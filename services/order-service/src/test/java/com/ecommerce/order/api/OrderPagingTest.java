package com.ecommerce.order.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * How far the list can be paged.
 *
 * <p><strong>Verified by breaking it:</strong> without {@code @Max} on {@code page}, the three
 * large pages were a 500, from Spring Data's {@code InvalidDataAccessApiUsageException}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderPagingTest {

    @Autowired
    private MockMvc mockMvc;

    @ParameterizedTest
    @ValueSource(ints = {-1, 21_474_837, 99_999_999, Integer.MAX_VALUE})
    void aPageOutsideTheLimitsIs400(int page) throws Exception {
        list(page).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void theLastPageAllowedIsEmptyRatherThanAnError() throws Exception {
        list(21_474_836).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());
    }

    private ResultActions list(int page) throws Exception {
        return mockMvc.perform(get("/api/orders?size=100&page=" + page)
                .with(jwt().jwt(token -> token.subject("customer-1"))
                        .authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"))));
    }
}
