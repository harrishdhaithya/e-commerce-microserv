package com.ecommerce.order.domain;

import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.MockedStatic;

import java.time.Instant;

import static com.ecommerce.order.OrderFixtures.line;
import static com.ecommerce.order.OrderFixtures.order;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

/**
 * An order keeps its times as the database will, so that placing it and reading it back give
 * the same answer.
 *
 * <p>The clock is replaced because a Mac's has only microseconds: there, nothing else would
 * notice the truncation missing. It matters on Linux, where the service runs.
 *
 * <p><strong>Verified by breaking it:</strong> with either truncation removed, from
 * {@code Order} or from {@code OrderEvent}, this failed on {@code 12:00:00.123456789Z}.
 */
class OrderTimestampTest {

    @Test
    void timesAreCutToTheMicrosecondsTheColumnsKeep() {
        Instant linux = Instant.parse("2027-01-01T12:00:00.123456789Z");
        Instant stored = Instant.parse("2027-01-01T12:00:00.123456Z");

        try (MockedStatic<Instant> clock = mockStatic(Instant.class, Answers.CALLS_REAL_METHODS)) {
            clock.when(Instant::now).thenReturn(linux);

            Order order = order(line("p1", "10.00", 1));
            order.transitionTo(OrderStatus.STOCK_RESERVED, OrderEventType.STOCK_RESERVED, null);

            assertThat(order.getPlacedAt()).isEqualTo(stored);
            assertThat(order.getEvents()).extracting(OrderEvent::getOccurredAt)
                    .containsExactly(stored, stored);
        }
    }
}
