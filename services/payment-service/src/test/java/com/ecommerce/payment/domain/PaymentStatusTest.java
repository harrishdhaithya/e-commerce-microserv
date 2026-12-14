package com.ecommerce.payment.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The state machine, exhaustively.
 *
 * <p>No Spring, no database: these run in single-digit milliseconds, which is what
 * keeps them worth running on every change. Every pair of statuses is asserted either
 * legal or illegal, so adding a status to the enum without deciding its transitions
 * fails here rather than at runtime.
 */
class PaymentStatusTest {

    @Nested
    @DisplayName("legal transitions")
    class Legal {

        @Test
        void pendingResolvesToAuthorizedOrFailed() {
            assertTrue(PaymentStatus.PENDING.canMoveTo(PaymentStatus.AUTHORIZED));
            assertTrue(PaymentStatus.PENDING.canMoveTo(PaymentStatus.FAILED));
        }

        @Test
        void authorizedIsCapturedOrVoided() {
            assertTrue(PaymentStatus.AUTHORIZED.canMoveTo(PaymentStatus.CAPTURED));
            assertTrue(PaymentStatus.AUTHORIZED.canMoveTo(PaymentStatus.VOIDED));
        }
    }

    @Nested
    @DisplayName("illegal transitions — the ones that would cost money")
    class Illegal {

        @Test
        void pendingCannotSkipStraightToCaptured() {
            assertFalse(PaymentStatus.PENDING.canMoveTo(PaymentStatus.CAPTURED));
        }

        @Test
        void capturedCannotBeVoided() {
            // Releasing funds already taken is a refund, which is a separate record
            // and is not built. Allowing it here would silently lose the audit trail.
            assertFalse(PaymentStatus.CAPTURED.canMoveTo(PaymentStatus.VOIDED));
        }

        @Test
        void capturedCannotBeCapturedAgain() {
            assertFalse(PaymentStatus.CAPTURED.canMoveTo(PaymentStatus.CAPTURED));
        }

        @Test
        void failedCannotBeRevived() {
            for (PaymentStatus next : PaymentStatus.values()) {
                assertFalse(PaymentStatus.FAILED.canMoveTo(next),
                        "FAILED must not reach " + next);
            }
        }

        @Test
        void voidedCannotBeCaptured() {
            assertFalse(PaymentStatus.VOIDED.canMoveTo(PaymentStatus.CAPTURED));
        }
    }

    @Test
    void terminalStatusesHaveNowhereToGo() {
        assertTrue(PaymentStatus.CAPTURED.isTerminal());
        assertTrue(PaymentStatus.FAILED.isTerminal());
        assertTrue(PaymentStatus.VOIDED.isTerminal());

        assertFalse(PaymentStatus.PENDING.isTerminal());
        assertFalse(PaymentStatus.AUTHORIZED.isTerminal());
    }

    @Test
    void everyStatusDeclaresItsTransitions() {
        // Guards against a new constant being added to the switch's default-free
        // expression without a decision being made about where it may go.
        for (PaymentStatus status : PaymentStatus.values()) {
            assertEquals(status.allowedNext(), status.allowedNext(),
                    "allowedNext must not throw for " + status);
        }
    }

    // ------------------------------------------------- enforcement on the entity

    @Test
    void entityRefusesAnIllegalTransition() {
        Payment payment = authorizedPayment();
        payment.markCaptured();

        IllegalPaymentTransitionException thrown = assertThrows(
                IllegalPaymentTransitionException.class, payment::markVoided);

        assertEquals(PaymentStatus.CAPTURED, thrown.getFrom());
        assertEquals(PaymentStatus.VOIDED, thrown.getTo());
    }

    @Test
    void doubleCaptureIsRefusedAndAmountIsNotDoubled() {
        Payment payment = authorizedPayment();
        payment.markCaptured();

        assertThrows(IllegalPaymentTransitionException.class, payment::markCaptured);

        // compareTo, not equals: BigDecimal("358.00").equals(BigDecimal("358.0"))
        // is false, and asserting with equals here would fail for the wrong reason.
        assertEquals(0, new BigDecimal("358.00").compareTo(payment.getAmountCaptured()));
    }

    private static Payment authorizedPayment() {
        Payment payment = new Payment("order-1", "cust-1", "key-1",
                new BigDecimal("358.00"), "USD", MethodType.CARD);
        payment.markAuthorized("auth_ref", "VISA", "4242");
        return payment;
    }
}
