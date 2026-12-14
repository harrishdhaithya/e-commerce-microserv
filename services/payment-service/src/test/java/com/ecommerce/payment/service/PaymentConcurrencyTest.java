package com.ecommerce.payment.service;

import com.ecommerce.payment.domain.MethodType;
import com.ecommerce.payment.domain.PaymentStatus;
import com.ecommerce.payment.repository.PaymentAttemptRepository;
import com.ecommerce.payment.repository.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The test this service exists to pass.
 *
 * <p>Double capture is to a payment service what overselling is to inventory: the
 * failure that costs real money and the one a naive implementation produces without
 * any error appearing in a log. Two threads capture the same authorization at the same
 * moment; exactly one must succeed, and {@code amount_captured} must equal the
 * authorized amount exactly once.
 *
 * <p>The mechanism is the {@code @Version} column on {@code payments}. Both threads
 * read {@code AUTHORIZED}, both pass the state-machine check, both call the gateway —
 * and Hibernate's {@code WHERE version = ?} makes the second update match zero rows,
 * so the loser fails instead of overwriting.
 *
 * <p>Three details make this a real race rather than a sequential loop in costume, and
 * getting any of them wrong makes the test pass for the wrong reason:
 *
 * <ul>
 *   <li><strong>The test method is not {@code @Transactional}.</strong> If it were,
 *       both threads would share one transaction and there would be no conflict to
 *       detect.</li>
 *   <li><strong>Each thread calls through the Spring bean</strong>, so every attempt
 *       gets its own transaction and its own read.</li>
 *   <li><strong>A latch lines the threads up.</strong> Without it they trickle in one
 *       at a time and never collide.</li>
 * </ul>
 *
 * <p><strong>Verified by breaking it:</strong> remove {@code @Version} from
 * {@link com.ecommerce.payment.domain.Payment} and this fails — both threads capture,
 * and the payment is marked captured twice. A concurrency test that still passes
 * without the mechanism it is testing is decoration.
 */
@SpringBootTest
@ActiveProfiles("test")
class PaymentConcurrencyTest {

    private static final int THREADS = 2;
    private static final BigDecimal AMOUNT = new BigDecimal("358.00");

    @Autowired
    private PaymentService service;

    @Autowired
    private PaymentRepository payments;

    @Autowired
    private PaymentAttemptRepository attempts;

    @BeforeEach
    void setUp() {
        attempts.deleteAll();
        payments.deleteAll();
    }

    private record Outcome(int captured, int rejected) {
    }

    /** Authorizes a payment, then fires THREADS concurrent captures at it. */
    private Outcome raceToCapture(String orderId) throws Exception {
        PaymentOutcome authorized = service.authorize(new AuthorizeCommand(
                orderId, "sub-customer", AMOUNT, "USD", MethodType.CARD,
                orderId + "-auth", UUID.randomUUID().toString()));
        assertTrue(authorized.isSuccess(), "fixture must start from an authorized payment");

        UUID id = authorized.payment().getPublicId();

        AtomicInteger captured = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(THREADS);

        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            for (int i = 0; i < THREADS; i++) {
                pool.submit(() -> {
                    try {
                        startGate.await();
                        service.capture(id, "corr-race");
                        captured.incrementAndGet();
                    } catch (Exception e) {
                        // Either the version check lost the race
                        // (OptimisticLockingFailureException) or the state machine
                        // refused a payment already captured
                        // (IllegalPaymentTransitionException). Both are correct
                        // rejections, and which one fires depends on the interleaving.
                        rejected.incrementAndGet();
                    } finally {
                        finished.countDown();
                    }
                });
            }
            startGate.countDown();
            assertTrue(finished.await(15, TimeUnit.SECONDS), "threads did not finish");
        }

        return new Outcome(captured.get(), rejected.get());
    }

    @RepeatedTest(20)
    void exactlyOneOfTwoConcurrentCapturesSucceeds() throws Exception {
        // A bare UUID: order_id is VARCHAR(36), which is exactly a UUID and no more.
        // A prefixed id overflows the column, and @RepeatedTest needs a fresh order
        // each round because order_id is unique.
        String orderId = UUID.randomUUID().toString();
        Outcome outcome = raceToCapture(orderId);

        assertEquals(1, outcome.captured(),
                "exactly one capture must succeed, got " + outcome.captured());
        assertEquals(THREADS - 1, outcome.rejected());

        var payment = payments.findByOrderId(orderId).orElseThrow();
        assertEquals(PaymentStatus.CAPTURED, payment.getStatus());

        // The money assertion. compareTo, because BigDecimal equality is
        // scale-sensitive and 358.00 does not equal 358.0000.
        assertEquals(0, AMOUNT.compareTo(payment.getAmountCaptured()),
                "captured amount must equal the authorized amount exactly once");
    }

    @Test
    void theLoserLeavesNoSuccessfulCaptureInTheAttemptLog() throws Exception {
        String orderId = UUID.randomUUID().toString();
        raceToCapture(orderId);

        var payment = payments.findByOrderId(orderId).orElseThrow();
        long successfulCaptures = attempts.findByPaymentIdOrderByIdAsc(payment.getId()).stream()
                .filter(a -> a.getOperation().name().equals("CAPTURE"))
                .filter(a -> a.getOutcome().name().equals("SUCCESS"))
                .count();

        // The losing thread's attempt row is rolled back with its transaction, which
        // here is the behaviour you want: it describes a capture that did not happen.
        assertEquals(1, successfulCaptures,
                "the attempt log must not claim the payment was captured twice");
    }
}
