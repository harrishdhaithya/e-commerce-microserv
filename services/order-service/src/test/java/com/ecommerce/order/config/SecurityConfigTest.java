package com.ecommerce.order.config;

import com.ecommerce.order.domain.IllegalOrderTransitionException;
import com.ecommerce.order.domain.OrderStatus;
import com.ecommerce.order.gateway.DownstreamRejectedException;
import com.ecommerce.order.gateway.DownstreamUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Who gets in, and which status a domain failure becomes.
 *
 * <p>A controller that exists only here throws the exceptions, because checkout cannot
 * produce all of them on demand.
 *
 * <p><strong>Verified by breaking it:</strong> with {@code @RestControllerAdvice} removed
 * from {@code OrderExceptionHandler}, both 409 tests failed with "expected:&lt;409&gt; but
 * was:&lt;500&gt;". The shared catch-all had taken over. Repeated when the two downstream
 * exceptions were added; those tests failed the same way, 503 and 502 both becoming 500.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(SecurityConfigTest.ThrowingController.class)
class SecurityConfigTest {

    private static final UUID ORDER_ID = UUID.randomUUID();

    @Autowired
    private MockMvc mockMvc;

    @Test
    void anIllegalTransitionIs409() throws Exception {
        mockMvc.perform(get("/test/illegal-transition").with(jwt()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value(containsString("cannot become SHIPPED")))
                .andExpect(jsonPath("$.path").value("/test/illegal-transition"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
    }

    @Test
    void aLostOptimisticLockIs409() throws Exception {
        mockMvc.perform(get("/test/optimistic-lock").with(jwt()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value(containsString("modified concurrently")))
                .andExpect(jsonPath("$.path").value("/test/optimistic-lock"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
    }

    /** The outcome is unknown, and the customer learns nothing about why. */
    @Test
    void anUnavailableServiceIs503WithoutItsMessage() throws Exception {
        mockMvc.perform(get("/test/downstream-unavailable").with(jwt()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.error").value("Service Unavailable"))
                .andExpect(jsonPath("$.message").value(containsString("outcome is unknown")))
                .andExpect(jsonPath("$.path").value("/test/downstream-unavailable"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andExpect(content().string(not(containsString("internal detail"))))
                .andExpect(content().string(not(containsString("payment-service"))));
    }

    @Test
    void aRejectedCallIs502WithoutItsMessage() throws Exception {
        mockMvc.perform(get("/test/downstream-rejected").with(jwt()))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.error").value("Bad Gateway"))
                .andExpect(jsonPath("$.message").value(containsString("refused to process it")))
                .andExpect(jsonPath("$.path").value("/test/downstream-rejected"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andExpect(content().string(not(containsString("internal detail"))))
                .andExpect(content().string(not(containsString("payment-service"))));
    }

    @Test
    void aRequestWithoutATokenIs401() throws Exception {
        mockMvc.perform(get("/test/illegal-transition")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
    }

    @Test
    void healthNeedsNoToken() throws Exception {
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @RestController
    static class ThrowingController {

        @GetMapping("/test/illegal-transition")
        void illegalTransition() {
            throw new IllegalOrderTransitionException(
                    ORDER_ID, OrderStatus.PENDING, OrderStatus.SHIPPED);
        }

        @GetMapping("/test/optimistic-lock")
        void optimisticLock() {
            // The subclass Spring really throws when the version check fails.
            throw new ObjectOptimisticLockingFailureException("Order", 1L);
        }

        @GetMapping("/test/downstream-unavailable")
        void downstreamUnavailable() {
            throw new DownstreamUnavailableException("payment-service", "internal detail", null);
        }

        @GetMapping("/test/downstream-rejected")
        void downstreamRejected() {
            throw new DownstreamRejectedException("payment-service", 409, "internal detail");
        }
    }
}
