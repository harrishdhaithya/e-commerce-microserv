package com.ecommerce.payment.service;

import com.ecommerce.common.web.ConflictException;
import com.ecommerce.common.web.ResourceNotFoundException;
import com.ecommerce.payment.config.PaymentProperties;
import com.ecommerce.payment.domain.AttemptOperation;
import com.ecommerce.payment.domain.AttemptOutcome;
import com.ecommerce.payment.domain.IllegalPaymentTransitionException;
import com.ecommerce.payment.domain.Payment;
import com.ecommerce.payment.domain.PaymentAttempt;
import com.ecommerce.payment.domain.PaymentStatus;
import com.ecommerce.payment.gateway.GatewayResult;
import com.ecommerce.payment.gateway.PaymentGateway;
import com.ecommerce.payment.repository.PaymentAttemptRepository;
import com.ecommerce.payment.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Authorize, capture, void.
 *
 * <p>Three invariants hold this service together, and all three are about not taking
 * money twice:
 *
 * <ol>
 *   <li><strong>One payment per order</strong>, enforced by a unique constraint rather
 *       than a check — a constraint holds when two requests interleave.</li>
 *   <li><strong>A repeated idempotency key never reaches the gateway.</strong> It
 *       returns the original outcome, so a caller that lost the response to a timeout
 *       can safely ask again.</li>
 *   <li><strong>Status changes go through the state machine</strong>
 *       ({@link PaymentStatus}), never a setter, so capturing twice is impossible
 *       rather than merely unlikely.</li>
 * </ol>
 *
 * <p>The gateway is called inside the transaction, which in production would be wrong:
 * a remote call holds a pooled connection for its duration. It is tolerable here only
 * because the simulated gateway is in-process, and Phase 3 removes the question
 * entirely by making the whole interaction asynchronous.
 */
@Service
public class PaymentService {

    private final PaymentRepository payments;
    private final PaymentAttemptRepository attempts;
    private final PaymentGateway gateway;
    private final PaymentProperties properties;

    public PaymentService(PaymentRepository payments,
                          PaymentAttemptRepository attempts,
                          PaymentGateway gateway,
                          PaymentProperties properties) {
        this.payments = payments;
        this.attempts = attempts;
        this.gateway = gateway;
        this.properties = properties;
    }

    /**
     * Holds funds for an order.
     *
     * <p>Never throws for a decline or an unanswered gateway — see
     * {@link PaymentOutcome} for why. It throws only when the request itself is wrong:
     * an unsupported currency (400) or a second, differently-keyed attempt to pay the
     * same order (409).
     */
    @Transactional
    public PaymentOutcome authorize(AuthorizeCommand command) {
        if (!properties.supports(command.currency())) {
            throw new IllegalArgumentException(
                    "Unsupported currency: " + command.currency());
        }
        if (command.amount().signum() <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }

        // Idempotency first, before any state is touched. A caller retrying a request
        // whose response it never saw must get the original answer, not a conflict and
        // not a second authorization.
        var replayed = payments.findByIdempotencyKey(command.idempotencyKey());
        if (replayed.isPresent()) {
            return replayOf(replayed.get());
        }

        // A different key for an order that already has a payment is not a retry: it
        // is a second attempt to pay the same order. The unique constraint would catch
        // it anyway; checking here produces a message that says what happened.
        payments.findByOrderId(command.orderId()).ifPresent(existing -> {
            throw new ConflictException(
                    "Order %s already has payment %s in status %s"
                            .formatted(command.orderId(), existing.getPublicId(),
                                    existing.getStatus()));
        });

        Payment payment = payments.saveAndFlush(new Payment(
                command.orderId(),
                command.customerId(),
                command.idempotencyKey(),
                command.amount(),
                command.currency().toUpperCase(),
                command.methodType()));

        GatewayResult result = gateway.authorize(
                command.idempotencyKey(), payment.getAmount(), payment.getCurrency());

        recordAttempt(payment, AttemptOperation.AUTHORIZE, result, command.correlationId());

        if (result.isSuccess()) {
            payment.markAuthorized(result.reference(), result.brand(), result.last4());
        } else if (result.outcome() == AttemptOutcome.DECLINED) {
            payment.markFailed();
        }
        // TIMEOUT and ERROR deliberately leave the payment PENDING. Nobody refused
        // anything, so the true outcome is unknown: the issuer may well be holding
        // funds. Marking it FAILED here would be a guess, and a guess that loses money
        // if it is wrong.

        return PaymentOutcome.fresh(payment, result.outcome(), result.declineReason());
    }

    /** Takes funds previously held. Rejects anything not currently {@code AUTHORIZED}. */
    @Transactional
    public PaymentOutcome capture(UUID publicId, String correlationId) {
        Payment payment = requirePayment(publicId);

        // Checked before the gateway is called, so an illegal request costs nothing and
        // leaves no attempt row. transitionTo would catch it either way; failing early
        // keeps the log free of attempts that never happened.
        requireTransitionAllowed(payment, PaymentStatus.CAPTURED);

        GatewayResult result = gateway.capture(
                captureKey(payment), payment.getGatewayReference(), payment.getAmount());

        recordAttempt(payment, AttemptOperation.CAPTURE, result, correlationId);

        if (result.isSuccess()) {
            payment.markCaptured();
        }
        return PaymentOutcome.fresh(payment, result.outcome(), result.declineReason());
    }

    /**
     * Releases funds previously held, taking nothing. The saga's compensation step.
     *
     * <p>Cheap and invisible to the customer, which is the whole reason this project
     * authorizes at checkout and captures on confirmation rather than charging once.
     * Compensating a capture would mean a refund, which the customer sees.
     */
    @Transactional
    public PaymentOutcome voidAuthorization(UUID publicId, String correlationId) {
        Payment payment = requirePayment(publicId);
        requireTransitionAllowed(payment, PaymentStatus.VOIDED);

        GatewayResult result = gateway.voidAuthorization(
                voidKey(payment), payment.getGatewayReference());

        recordAttempt(payment, AttemptOperation.VOID, result, correlationId);

        if (result.isSuccess()) {
            payment.markVoided();
        }
        return PaymentOutcome.fresh(payment, result.outcome(), result.declineReason());
    }

    @Transactional(readOnly = true)
    public Payment requirePayment(UUID publicId) {
        return payments.findByPublicId(publicId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Payment %s not found".formatted(publicId)));
    }

    @Transactional(readOnly = true)
    public Payment requireByOrderId(String orderId) {
        return payments.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No payment for order %s".formatted(orderId)));
    }

    @Transactional(readOnly = true)
    public List<PaymentAttempt> attemptsFor(UUID publicId) {
        return attempts.findByPaymentIdOrderByIdAsc(requirePayment(publicId).getId());
    }

    /**
     * Rebuilds an outcome from what was already recorded, without calling the gateway.
     *
     * <p>The stored attempts are the source of truth for "what happened last time":
     * the payment's status alone cannot distinguish a decline from an unanswered call,
     * since a timeout leaves it {@code PENDING} and so does a crash mid-authorize.
     */
    private PaymentOutcome replayOf(Payment payment) {
        AttemptOutcome outcome = switch (payment.getStatus()) {
            case AUTHORIZED, CAPTURED, VOIDED -> AttemptOutcome.SUCCESS;
            case FAILED -> AttemptOutcome.DECLINED;
            case PENDING -> AttemptOutcome.TIMEOUT;
        };

        String reason = attempts.findByPaymentIdOrderByIdAsc(payment.getId()).stream()
                .filter(a -> a.getOperation() == AttemptOperation.AUTHORIZE)
                .max(Comparator.comparing(PaymentAttempt::getId))
                .map(PaymentAttempt::getDeclineReason)
                .orElse(null);

        return PaymentOutcome.replay(payment, outcome, reason);
    }

    private void recordAttempt(Payment payment, AttemptOperation operation,
                               GatewayResult result, String correlationId) {
        attempts.save(new PaymentAttempt(
                payment.getId(),
                attempts.countByPaymentId(payment.getId()) + 1,
                operation,
                result.outcome(),
                result.declineReason(),
                result.reference(),
                correlationId));
    }

    private void requireTransitionAllowed(Payment payment, PaymentStatus next) {
        if (!payment.getStatus().canMoveTo(next)) {
            throw new IllegalPaymentTransitionException(
                    payment.getPublicId(), payment.getStatus(), next);
        }
    }

    /**
     * Derived keys for the follow-up operations.
     *
     * <p>Each operation on a payment needs its own idempotency key — reusing the
     * authorize key for the capture would make a real provider treat the capture as a
     * duplicate of the authorization and return the wrong thing. Deriving them from
     * the payment's own id keeps them stable across retries without the caller having
     * to supply and store three keys per order.
     */
    private String captureKey(Payment payment) {
        return payment.getPublicId() + "-capture";
    }

    private String voidKey(Payment payment) {
        return payment.getPublicId() + "-void";
    }

    /** Exposed for the concurrency test, which needs a second reader of raw state. */
    BigDecimal capturedAmount(UUID publicId) {
        return requirePayment(publicId).getAmountCaptured();
    }
}
