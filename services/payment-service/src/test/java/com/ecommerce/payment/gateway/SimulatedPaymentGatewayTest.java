package com.ecommerce.payment.gateway;

import com.ecommerce.payment.config.PaymentProperties;
import com.ecommerce.payment.domain.AttemptOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The failure triggers, pinned down.
 *
 * <p>Worth testing despite being a simulation: every saga test downstream selects its
 * scenario through these suffixes, so if the mapping drifts, a Phase 3 compensation
 * test starts passing because the payment succeeded rather than because compensation
 * worked.
 *
 * <p>Constructed directly, with no Spring context. The gateway has one dependency and
 * no state.
 */
class SimulatedPaymentGatewayTest {

    private final SimulatedPaymentGateway gateway = new SimulatedPaymentGateway(
            new PaymentProperties(Duration.ZERO, Set.of("USD", "EUR", "GBP")));

    @ParameterizedTest
    @CsvSource({
            "10.01, DECLINED",
            "10.02, DECLINED",
            "10.03, TIMEOUT",
            "10.04, ERROR",
            "10.00, SUCCESS",
            "10.05, SUCCESS",
            "10.99, SUCCESS"
    })
    void amountSuffixSelectsTheOutcome(String amount, AttemptOutcome expected) {
        GatewayResult result = gateway.authorize("key", new BigDecimal(amount), "USD");
        assertEquals(expected, result.outcome());
    }

    @ParameterizedTest
    @CsvSource({
            "10.01, Insufficient funds",
            "10.02, Card expired"
    })
    void declinesCarryTheIssuerReason(String amount, String expectedReason) {
        GatewayResult result = gateway.authorize("key", new BigDecimal(amount), "USD");
        assertEquals(expectedReason, result.declineReason());
    }

    @Test
    void successCarriesAReferenceAndDisplayOnlyCardDetail() {
        GatewayResult result = gateway.authorize("key", new BigDecimal("50.00"), "USD");

        assertTrue(result.isSuccess());
        assertNotNull(result.reference());
        assertEquals("VISA", result.brand());
        assertEquals("4242", result.last4());
        assertNull(result.declineReason());
    }

    @Test
    void aDeclineIsFinalButAnUnansweredCallIsNot() {
        // The distinction the whole saga turns on: a decline cancels the order, an
        // indeterminate outcome must be retried with the same idempotency key.
        assertFalse(gateway.authorize("k", new BigDecimal("10.01"), "USD").isIndeterminate());
        assertTrue(gateway.authorize("k", new BigDecimal("10.03"), "USD").isIndeterminate());
        assertTrue(gateway.authorize("k", new BigDecimal("10.04"), "USD").isIndeterminate());
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.01", "10.02", "10.03", "10.04"})
    void captureAndVoidIgnoreTheAmountTriggers(String amount) {
        // Only authorization inspects the amount. Capture and void answer about an
        // authorization that already exists, so failing them on the same suffix would
        // describe a payment no real provider can produce: one that was declined and
        // is nonetheless sitting there authorized.
        assertTrue(gateway.capture("k", "auth_ref", new BigDecimal(amount)).isSuccess());
        assertTrue(gateway.voidAuthorization("k", "auth_ref").isSuccess());
    }

    @Test
    void amountsWithMoreThanTwoDecimalsAreRoundedRatherThanRejected() {
        // 10.0149 rounds to 10.01, which is the decline trigger. Validating the scale
        // is the caller's job; the gateway must not throw on it.
        assertEquals(AttemptOutcome.DECLINED,
                gateway.authorize("k", new BigDecimal("10.0149"), "USD").outcome());
    }

    @Test
    void largeAmountsStillTrigger() {
        // Guards the remainder arithmetic: movePointRight on a big value must not
        // overflow the int conversion into a wrong trigger.
        assertEquals(AttemptOutcome.TIMEOUT,
                gateway.authorize("k", new BigDecimal("999999999.03"), "USD").outcome());
    }

    @Test
    void configuredDelayIsActuallyApplied() {
        PaymentGateway slow = new SimulatedPaymentGateway(
                new PaymentProperties(Duration.ofMillis(60), Set.of("USD")));

        long start = System.nanoTime();
        slow.authorize("key", new BigDecimal("25.00"), "USD");
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertTrue(elapsedMillis >= 50,
                "expected the configured delay to apply, took " + elapsedMillis + "ms");
    }
}
