package com.ecommerce.payment.api;

import com.ecommerce.payment.domain.MethodType;
import com.ecommerce.payment.domain.PaymentStatus;
import com.ecommerce.payment.repository.PaymentAttemptRepository;
import com.ecommerce.payment.repository.PaymentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentApiTest {

    private static final String CUSTOMER_SUB = "sub-customer-0001";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private PaymentRepository payments;

    @Autowired
    private PaymentAttemptRepository attempts;

    @BeforeEach
    void setUp() {
        // Attempts first: a foreign key points at payments.
        attempts.deleteAll();
        payments.deleteAll();
    }

    // --------------------------------------------------------------- principals

    /** order-service's posture until Phase 3 gives services their own credentials. */
    private static RequestPostProcessor service() {
        return jwt().jwt(b -> b.subject("sub-order-service"))
                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    private static RequestPostProcessor customer() {
        return jwt().jwt(b -> b.subject(CUSTOMER_SUB))
                .authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"));
    }

    private static RequestPostProcessor otherCustomer() {
        return jwt().jwt(b -> b.subject("sub-someone-else"))
                .authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER"));
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> authorizeBody(String orderId, String amount, String key) {
        return Map.of(
                "orderId", orderId,
                "customerId", CUSTOMER_SUB,
                "amount", amount,
                "currency", "USD",
                "methodType", MethodType.CARD.name(),
                "idempotencyKey", key);
    }

    private String authorizeExpectingSuccess(String orderId, String amount, String key)
            throws Exception {
        String response = mockMvc.perform(post("/api/payments/authorize")
                        .with(service())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(authorizeBody(orderId, amount, key))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andReturn().getResponse().getContentAsString();

        return json.readTree(response).get("id").asText();
    }

    // ---------------------------------------------------------------- authorize

    @Nested
    @DisplayName("POST /api/payments/authorize")
    class Authorize {

        @Test
        void holdsFundsAndReturns201() throws Exception {
            mockMvc.perform(post("/api/payments/authorize")
                            .with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-1", "358.00", "order-1-auth"))))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                    .andExpect(jsonPath("$.gatewayReference").isNotEmpty())
                    .andExpect(jsonPath("$.methodBrand").value("VISA"))
                    .andExpect(jsonPath("$.methodLast4").value("4242"))
                    .andExpect(jsonPath("$.amountCaptured").value(0))
                    // Authorization holds funds; it does not take them.
                    .andExpect(jsonPath("$.declineReason").doesNotExist());
        }

        /**
         * The regression test for a bug this project has now had three times: a
         * domain exception reaching {@code GlobalExceptionHandler}'s catch-all and
         * coming back as 500. Without this assertion the shadowing is invisible.
         */
        @Test
        void declineIs402NotAServerError() throws Exception {
            mockMvc.perform(post("/api/payments/authorize")
                            .with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-2", "49.01", "order-2-auth"))))
                    .andExpect(status().isPaymentRequired())
                    .andExpect(jsonPath("$.status").value(402))
                    .andExpect(jsonPath("$.message").value(
                            org.hamcrest.Matchers.containsString("Insufficient funds")));
        }

        @Test
        void declinedPaymentIsRecordedAsFailedWithItsReason() throws Exception {
            mockMvc.perform(post("/api/payments/authorize")
                            .with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-3", "49.02", "order-3-auth"))))
                    .andExpect(status().isPaymentRequired());

            // The row and its attempt must survive the 402. If the service threw from
            // inside the transaction, both would have been rolled back and the
            // question "why did this fail?" would be unanswerable.
            var payment = payments.findByOrderId("order-3").orElseThrow();
            assertEquals(PaymentStatus.FAILED, payment.getStatus());

            var log = attempts.findByPaymentIdOrderByIdAsc(payment.getId());
            assertEquals(1, log.size());
            assertEquals("Card expired", log.get(0).getDeclineReason());
        }

        @Test
        void gatewayTimeoutIs504AndLeavesThePaymentPending() throws Exception {
            mockMvc.perform(post("/api/payments/authorize")
                            .with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-4", "120.03", "order-4-auth"))))
                    .andExpect(status().isGatewayTimeout());

            // PENDING, not FAILED. Nobody refused anything, so the issuer may be
            // holding funds — and guessing FAILED is the guess that loses money.
            var payment = payments.findByOrderId("order-4").orElseThrow();
            assertEquals(PaymentStatus.PENDING, payment.getStatus());

            var log = attempts.findByPaymentIdOrderByIdAsc(payment.getId());
            assertEquals(1, log.size());
            assertEquals("TIMEOUT", log.get(0).getOutcome().name());
        }

        @Test
        void repeatedIdempotencyKeyReturnsTheOriginalAndCallsTheGatewayOnce()
                throws Exception {
            String first = authorizeExpectingSuccess("order-5", "75.00", "order-5-auth");

            // 200, not 201: a retry created nothing.
            String second = mockMvc.perform(post("/api/payments/authorize")
                            .with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-5", "75.00", "order-5-auth"))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                    .andReturn().getResponse().getContentAsString();

            assertEquals(first, json.readTree(second).get("id").asText(),
                    "a replay must return the original payment, not a new one");

            var payment = payments.findByOrderId("order-5").orElseThrow();
            assertEquals(1, attempts.countByPaymentId(payment.getId()),
                    "the gateway must not be called twice for one idempotency key");
        }

        @Test
        void replayOfADeclineIsStill402() throws Exception {
            var body = json.writeValueAsString(authorizeBody("order-6", "10.01", "order-6-auth"));

            mockMvc.perform(post("/api/payments/authorize").with(service())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isPaymentRequired());

            // The replay must reproduce the outcome, not quietly succeed because the
            // row now exists.
            mockMvc.perform(post("/api/payments/authorize").with(service())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isPaymentRequired())
                    .andExpect(jsonPath("$.message").value(
                            org.hamcrest.Matchers.containsString("Insufficient funds")));
        }

        @Test
        void secondPaymentForOneOrderUnderADifferentKeyIs409() throws Exception {
            authorizeExpectingSuccess("order-7", "30.00", "order-7-auth");

            mockMvc.perform(post("/api/payments/authorize")
                            .with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-7", "30.00", "order-7-auth-RETRY"))))
                    .andExpect(status().isConflict());
        }

        @Test
        void unsupportedCurrencyIs400() throws Exception {
            Map<String, Object> body = Map.of(
                    "orderId", "order-8", "customerId", CUSTOMER_SUB, "amount", "30.00",
                    "currency", "JPY", "methodType", "CARD", "idempotencyKey", "order-8-auth");

            mockMvc.perform(post("/api/payments/authorize").with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(body)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void zeroAndNegativeAmountsAre400() throws Exception {
            for (String amount : new String[] {"0.00", "-5.00"}) {
                mockMvc.perform(post("/api/payments/authorize").with(service())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(
                                        authorizeBody("order-9", amount, "order-9-" + amount))))
                        .andExpect(status().isBadRequest());
            }
        }

        @Test
        void missingIdempotencyKeyIs400() throws Exception {
            Map<String, Object> body = Map.of(
                    "orderId", "order-10", "customerId", CUSTOMER_SUB, "amount", "30.00",
                    "currency", "USD", "methodType", "CARD", "idempotencyKey", "  ");

            mockMvc.perform(post("/api/payments/authorize").with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(body)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void customersCannotAuthorize() throws Exception {
            // A client able to authorize directly could take money against any order.
            mockMvc.perform(post("/api/payments/authorize")
                            .with(customer())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-11", "30.00", "order-11-auth"))))
                    .andExpect(status().isForbidden());
        }

        @Test
        void anonymousCallersAre401() throws Exception {
            mockMvc.perform(post("/api/payments/authorize")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-12", "30.00", "order-12-auth"))))
                    .andExpect(status().isUnauthorized());
        }
    }

    // ------------------------------------------------------------------ capture

    @Nested
    @DisplayName("POST /api/payments/{id}/capture")
    class Capture {

        @Test
        void takesTheFullAuthorizedAmount() throws Exception {
            String id = authorizeExpectingSuccess("order-20", "358.00", "order-20-auth");

            mockMvc.perform(post("/api/payments/{id}/capture", id).with(service()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("CAPTURED"))
                    .andExpect(jsonPath("$.amountCaptured").value(358.0));
        }

        @Test
        void captureTwiceIs409() throws Exception {
            String id = authorizeExpectingSuccess("order-21", "40.00", "order-21-auth");

            mockMvc.perform(post("/api/payments/{id}/capture", id).with(service()))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/payments/{id}/capture", id).with(service()))
                    .andExpect(status().isConflict());
        }

        @Test
        void capturingAFailedPaymentIs409() throws Exception {
            mockMvc.perform(post("/api/payments/authorize").with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-22", "40.01", "order-22-auth"))))
                    .andExpect(status().isPaymentRequired());

            var payment = payments.findByOrderId("order-22").orElseThrow();

            mockMvc.perform(post("/api/payments/{id}/capture", payment.getPublicId())
                            .with(service()))
                    .andExpect(status().isConflict());
        }

        @Test
        void capturingAPendingPaymentIs409() throws Exception {
            // The timeout case. Capture must not be reachable while the authorization
            // outcome is unknown — that is the saga's problem to resolve first.
            mockMvc.perform(post("/api/payments/authorize").with(service())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    authorizeBody("order-23", "40.03", "order-23-auth"))))
                    .andExpect(status().isGatewayTimeout());

            var payment = payments.findByOrderId("order-23").orElseThrow();

            mockMvc.perform(post("/api/payments/{id}/capture", payment.getPublicId())
                            .with(service()))
                    .andExpect(status().isConflict());
        }

        @Test
        void anIllegalCaptureLeavesNoAttemptRow() throws Exception {
            String id = authorizeExpectingSuccess("order-24", "40.00", "order-24-auth");
            mockMvc.perform(post("/api/payments/{id}/capture", id).with(service()))
                    .andExpect(status().isOk());

            var payment = payments.findByOrderId("order-24").orElseThrow();
            int before = attempts.countByPaymentId(payment.getId());

            mockMvc.perform(post("/api/payments/{id}/capture", id).with(service()))
                    .andExpect(status().isConflict());

            assertEquals(before, attempts.countByPaymentId(payment.getId()),
                    "a rejected request never reached the gateway, so it logs nothing");
        }

        @Test
        void unknownPaymentIs404() throws Exception {
            mockMvc.perform(post("/api/payments/{id}/capture",
                            "11111111-2222-4333-8444-555555555555").with(service()))
                    .andExpect(status().isNotFound());
        }
    }

    // --------------------------------------------------------------------- void

    @Nested
    @DisplayName("POST /api/payments/{id}/void")
    class Void {

        @Test
        void releasesTheHoldWithoutTakingAnything() throws Exception {
            String id = authorizeExpectingSuccess("order-30", "80.00", "order-30-auth");

            mockMvc.perform(post("/api/payments/{id}/void", id).with(service()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("VOIDED"))
                    .andExpect(jsonPath("$.amountCaptured").value(0));
        }

        @Test
        void voidingACapturedPaymentIs409() throws Exception {
            String id = authorizeExpectingSuccess("order-31", "80.00", "order-31-auth");
            mockMvc.perform(post("/api/payments/{id}/capture", id).with(service()))
                    .andExpect(status().isOk());

            // Undoing a capture is a refund, which the customer sees and which is not
            // built. The state machine refuses rather than quietly voiding.
            mockMvc.perform(post("/api/payments/{id}/void", id).with(service()))
                    .andExpect(status().isConflict());
        }

        @Test
        void voidTwiceIs409() throws Exception {
            String id = authorizeExpectingSuccess("order-32", "80.00", "order-32-auth");

            mockMvc.perform(post("/api/payments/{id}/void", id).with(service()))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/payments/{id}/void", id).with(service()))
                    .andExpect(status().isConflict());
        }
    }

    // --------------------------------------------------------------------- reads

    @Nested
    @DisplayName("reads and ownership")
    class Reads {

        @Test
        void aCustomerReadsTheirOwnPayment() throws Exception {
            String id = authorizeExpectingSuccess("order-40", "90.00", "order-40-auth");

            mockMvc.perform(get("/api/payments/{id}", id).with(customer()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.orderId").value("order-40"));
        }

        @Test
        void anotherCustomerGets403() throws Exception {
            String id = authorizeExpectingSuccess("order-41", "90.00", "order-41-auth");

            mockMvc.perform(get("/api/payments/{id}", id).with(otherCustomer()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void adminReadsAnyPayment() throws Exception {
            String id = authorizeExpectingSuccess("order-42", "90.00", "order-42-auth");

            mockMvc.perform(get("/api/payments/{id}", id).with(service()))
                    .andExpect(status().isOk());
        }

        @Test
        void lookupByOrderIdRespectsOwnership() throws Exception {
            authorizeExpectingSuccess("order-43", "90.00", "order-43-auth");

            mockMvc.perform(get("/api/payments").param("orderId", "order-43").with(customer()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.orderId").value("order-43"));

            mockMvc.perform(get("/api/payments").param("orderId", "order-43")
                            .with(otherCustomer()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void unknownOrderIs404() throws Exception {
            mockMvc.perform(get("/api/payments").param("orderId", "nope").with(service()))
                    .andExpect(status().isNotFound());
        }

        @Test
        void attemptLogIsAdminOnlyAndOrderedOldestFirst() throws Exception {
            String id = authorizeExpectingSuccess("order-44", "90.00", "order-44-auth");
            mockMvc.perform(post("/api/payments/{id}/capture", id).with(service()))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/payments/{id}/attempts", id).with(service()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2))
                    .andExpect(jsonPath("$[0].operation").value("AUTHORIZE"))
                    .andExpect(jsonPath("$[0].attemptNumber").value(1))
                    .andExpect(jsonPath("$[1].operation").value("CAPTURE"))
                    .andExpect(jsonPath("$[1].attemptNumber").value(2));

            mockMvc.perform(get("/api/payments/{id}/attempts", id).with(customer()))
                    .andExpect(status().isForbidden());
        }

        @Test
        void responseNeverCarriesCardData() throws Exception {
            String id = authorizeExpectingSuccess("order-45", "90.00", "order-45-auth");

            String body = mockMvc.perform(get("/api/payments/{id}", id).with(customer()))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            // last4 and brand are display-only and expected; anything resembling a
            // full card number, CVV or expiry must never appear.
            for (String forbidden : new String[] {"cardNumber", "pan", "cvv", "expiry",
                                                  "cardholder"}) {
                org.junit.jupiter.api.Assertions.assertFalse(
                        body.toLowerCase().contains(forbidden.toLowerCase()),
                        "payment response must not expose " + forbidden);
            }
        }
    }

    // ------------------------------------------------------------------- amounts

    @Test
    void capturedAmountIsExactToFourDecimals() throws Exception {
        String id = authorizeExpectingSuccess("order-50", "19.9999", "order-50-auth");

        mockMvc.perform(post("/api/payments/{id}/capture", id).with(service()))
                .andExpect(status().isOk());

        var payment = payments.findByOrderId("order-50").orElseThrow();
        // compareTo: BigDecimal equality is scale-sensitive, so equals would fail here
        // for a reason that has nothing to do with the behaviour under test.
        assertEquals(0, new BigDecimal("19.9999").compareTo(payment.getAmountCaptured()));
    }
}
