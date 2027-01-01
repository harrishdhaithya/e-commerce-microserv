package com.ecommerce.order.acceptance;

import com.ecommerce.order.acceptance.Neighbours.Operation;
import com.ecommerce.order.acceptance.Neighbours.Reply;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static com.ecommerce.order.acceptance.Neighbours.Operation.AUTHORIZE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.CAPTURE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.COMMIT;
import static com.ecommerce.order.acceptance.Neighbours.Operation.FIND_ADDRESS;
import static com.ecommerce.order.acceptance.Neighbours.Operation.RELEASE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.RESERVE;
import static com.ecommerce.order.acceptance.Neighbours.Operation.VALIDATE_CART;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checkout that breaks halfway: acceptance tests 6 and 7. The order vanishes and nobody
 * tidies up, on purpose. Phase 3 is measured against this.
 *
 * <p>Each step lists every call that should have been sent, ending with the one that failed.
 * Matching the list exactly rules out a cleanup, a resend and a further step all at once.
 * Cleanup sent during the request is always caught, because a stub logs a call when it arrives
 * and the request has finished by then. Cleanup sent from the background is caught only within
 * {@link #PATIENCE}.
 *
 * <p><strong>Verified by breaking it:</strong> see the table in docs/services/order-service.md.
 */
class CheckoutFailureAcceptanceTest extends AcceptanceTestBase {

    private static final Duration PATIENCE = Duration.ofMillis(300);

    enum Step {
        RESERVE_1(1, RESERVE),
        RESERVE_2(2, RESERVE, RESERVE),
        AUTHORIZE_PAYMENT(1, RESERVE, RESERVE, AUTHORIZE),
        COMMIT_1(1, RESERVE, RESERVE, AUTHORIZE, COMMIT),
        COMMIT_2(2, RESERVE, RESERVE, AUTHORIZE, COMMIT, COMMIT),
        CAPTURE_PAYMENT(1, RESERVE, RESERVE, AUTHORIZE, COMMIT, COMMIT, CAPTURE),
        RELEASE_AFTER_A_REFUSED_LINE(1, RESERVE, RESERVE, RELEASE) {
            @Override
            void arrange() {
                NEIGHBOURS.answer(RESERVE, 2, Neighbours.insufficientStock("SKU-2"));
            }
        },
        /** Two lines are held, and the second release is never sent. */
        FIRST_RELEASE_AFTER_A_DECLINE(1, RESERVE, RESERVE, AUTHORIZE, RELEASE) {
            @Override
            void arrange() {
                NEIGHBOURS.answer(AUTHORIZE, 1, Neighbours.declined());
            }
        };

        final int occurrence;
        final List<Operation> sent;

        Step(int occurrence, Operation... sent) {
            this.occurrence = occurrence;
            this.sent = List.of(sent);
        }

        void arrange() {
        }

        void failsWith(Reply reply) {
            arrange();
            NEIGHBOURS.answer(sent.getLast(), occurrence, reply);
        }
    }

    @ParameterizedTest
    @EnumSource(Step.class)
    void acceptance6_noAnswerLeavesNoOrderAndNoCleanup(Step step) throws Exception {
        step.failsWith(switch (step) {
            case RESERVE_1, COMMIT_2, RELEASE_AFTER_A_REFUSED_LINE -> Neighbours.drop();
            case RESERVE_2, COMMIT_1, FIRST_RELEASE_AFTER_A_DECLINE -> NEIGHBOURS.hang();
            // How payment-service really reports a gateway that timed out.
            case AUTHORIZE_PAYMENT, CAPTURE_PAYMENT -> Neighbours.gatewayTimeout();
        });

        send(checkout(), customer(ADA)).expectError(503);

        assertStoppedAt(step);
    }

    @ParameterizedTest
    @EnumSource(value = Step.class, mode = EnumSource.Mode.EXCLUDE, names = {"RESERVE_1", "RESERVE_2"})
    void acceptance7_anUnexpectedRejectionLeavesNoOrderAndNoCleanup(Step step) throws Exception {
        step.failsWith(switch (step) {
            // PaymentService.authorize: another payment exists, and may be holding money.
            case AUTHORIZE_PAYMENT -> Neighbours.error(409, "Conflict",
                    "Order 1 already has payment 2 in status AUTHORIZED");
            // IllegalPaymentTransitionException, a 409 from payment-service's SecurityConfig.
            case CAPTURE_PAYMENT -> Neighbours.error(409, "Conflict",
                    "Payment 2 cannot become CAPTURED");
            default -> Neighbours.alreadyExpired();
        });

        send(checkout(), customer(ADA)).expectError(502);

        assertStoppedAt(step);
    }

    private void assertStoppedAt(Step step) throws InterruptedException {
        List<Operation> expected = new ArrayList<>(List.of(VALIDATE_CART, FIND_ADDRESS));
        expected.addAll(step.sent);

        assertThat(NEIGHBOURS.operations()).containsExactlyElementsOf(expected);
        // Two reservations or commits are for two lines, not one line sent twice.
        assertThat(NEIGHBOURS.calls()).as("each request is sent once")
                .extracting(call -> call.method() + " " + call.path() + " " + call.body())
                .doesNotHaveDuplicates();
        assertNothingSaved();

        NEIGHBOURS.waitForAnotherCall(PATIENCE);
        assertThat(NEIGHBOURS.operations()).as("calls sent after the answer")
                .containsExactlyElementsOf(expected);
        assertNothingSaved();
    }
}
