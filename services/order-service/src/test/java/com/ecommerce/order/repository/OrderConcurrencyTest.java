package com.ecommerce.order.repository;

import com.ecommerce.order.OrderFixtures;
import com.ecommerce.order.domain.Order;
import com.ecommerce.order.domain.OrderEventType;
import com.ecommerce.order.domain.OrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.ecommerce.order.OrderFixtures.line;
import static com.ecommerce.order.OrderFixtures.order;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checkout reserves stock at the moment the customer cancels. Exactly one may win.
 *
 * <p>The state machine cannot settle this alone: both transactions read {@code PENDING},
 * and both moves are legal from there. The {@code @Version} column does, by making the
 * second update match no rows.
 *
 * <p>The barrier sits <em>after</em> both threads have loaded the order, unlike the start
 * gate in payment-service's test. Both are therefore certain to hold the same version, so
 * the loser can only fail on the version check and never on the state machine.
 *
 * <p><strong>Verified by breaking it:</strong> with {@code @Version} removed from
 * {@link Order}, all 20 repetitions failed with "exactly one must win; reserve failed with
 * null, cancel failed with null" - both threads succeeded, and one silently overwrote the
 * other.
 */
@SpringBootTest
@ActiveProfiles("test")
class OrderConcurrencyTest {

    @Autowired
    private OrderRepository orders;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        OrderFixtures.deleteAll(jdbc);
    }

    @RepeatedTest(20)
    void exactlyOneOfTwoConcurrentTransitionsWins() throws Exception {
        UUID id = orders.save(order(line("p1", "10.00", 1))).getPublicId();
        CyclicBarrier bothLoaded = new CyclicBarrier(2);

        Throwable reserveFailure;
        Throwable cancelFailure;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> reserve = pool.submit(() -> transition(id, bothLoaded,
                    OrderStatus.STOCK_RESERVED, OrderEventType.STOCK_RESERVED));
            Future<?> cancel = pool.submit(() -> transition(id, bothLoaded,
                    OrderStatus.CANCELLED, OrderEventType.CANCELLED_BY_CUSTOMER));
            reserveFailure = failureOf(reserve);
            cancelFailure = failureOf(cancel);
        }

        assertThat(reserveFailure == null ^ cancelFailure == null)
                .as("exactly one must win; reserve failed with %s, cancel failed with %s",
                        reserveFailure, cancelFailure)
                .isTrue();
        assertThat(reserveFailure == null ? cancelFailure : reserveFailure)
                .isInstanceOf(OptimisticLockingFailureException.class);

        String winner = reserveFailure == null ? "STOCK_RESERVED" : "CANCELLED";
        assertThat(jdbc.queryForObject("SELECT status FROM orders", String.class)).isEqualTo(winner);
        // The loser's event rolled back with its transaction.
        List<String> history = jdbc.queryForList(
                "SELECT to_status FROM order_events ORDER BY id", String.class);
        assertThat(history).containsExactly("PENDING", winner);
    }

    private void transition(UUID id, CyclicBarrier bothLoaded, OrderStatus next,
                            OrderEventType type) {
        tx.executeWithoutResult(status -> {
            Order order = orders.findByPublicId(id).orElseThrow();
            try {
                bothLoaded.await(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("the other thread never loaded the order", e);
            }
            order.transitionTo(next, type, null);
        });
    }

    private static Throwable failureOf(Future<?> future) throws Exception {
        try {
            future.get(15, TimeUnit.SECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }
}
