package com.ecommerce.order.domain;

import com.ecommerce.order.OrderFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static com.ecommerce.order.OrderFixtures.line;
import static com.ecommerce.order.OrderFixtures.order;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The aggregate's own rules, with no Spring and no database. */
class OrderTest {

    @Nested
    @DisplayName("placing an order")
    class Placing {

        @Test
        void startsPendingWithOneCreationEventThatHasNoFromStatus() {
            Order order = order(line("p1", "10.00", 1));

            assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
            assertThat(order.getPublicId()).as("assigned before any save").isNotNull();
            assertThat(order.getEvents()).singleElement().satisfies(event -> {
                assertThat(event.getFromStatus()).isNull();
                assertThat(event.getToStatus()).isEqualTo(OrderStatus.PENDING);
                assertThat(event.getEventType()).isEqualTo(OrderEventType.ORDER_PLACED);
            });
        }

        @Test
        void totalsAreExactWithFourDecimalPlaces() {
            Order order = order("4.9900", "0.0001",
                    line("p1", "19.9999", 3),
                    line("p2", "0.1", 7));

            assertThat(order.getItems().get(0).getLineTotal()).isEqualByComparingTo("59.9997");
            assertThat(order.getItems().get(1).getLineTotal()).isEqualByComparingTo("0.7");
            assertThat(order.getSubtotal()).isEqualByComparingTo("60.6997");
            assertThat(order.getTotal()).isEqualByComparingTo("65.6898");
        }

        @Test
        void freeLinesAreAllowedWhenSomethingIsCharged() {
            assertThat(order(line("gift", "0", 1), line("p1", "1", 1)).getTotal())
                    .isEqualByComparingTo("7.50");
        }
    }

    @Nested
    @DisplayName("invalid input is an IllegalArgumentException, so it maps to 400 rather than 500")
    class InvalidInput {

        @Test
        void noLines() {
            assertRejected(() -> order(), "at least one line");
            assertRejected(() -> new Order("sub", "a@example.com", "USD", OrderFixtures.address(),
                    null, BigDecimal.ONE, BigDecimal.ONE), "at least one line");
        }

        @Test
        void theSameProductTwice() {
            assertRejected(() -> order(line("p1", "1", 1), line("p1", "1", 2)),
                    "more than one line");
        }

        @Test
        void quantityBelowOne() {
            assertRejected(() -> line("p1", "1", 0), "Quantity");
            assertRejected(() -> line("p1", "1", -1), "Quantity");
        }

        @Test
        void negativeAmounts() {
            assertRejected(() -> line("p1", "-0.01", 1), "Unit price must not be negative");
            assertRejected(() -> order("-0.01", "0", line("p1", "1", 1)),
                    "Shipping cost must not be negative");
            assertRejected(() -> order("0", "-0.01", line("p1", "1", 1)),
                    "Tax must not be negative");
        }

        @Test
        void totalOfZero() {
            assertRejected(() -> order("0", "0", line("gift", "0", 1)), "greater than zero");
        }

        @Test
        void moreThanFourDecimalPlaces() {
            assertRejected(() -> line("p1", "1.00001", 1), "Unit price must not have more than 4");
            assertRejected(() -> order("1.00001", "0", line("p1", "1", 1)),
                    "Shipping cost must not have more than 4");
            assertRejected(() -> order("0", "1.00001", line("p1", "1", 1)),
                    "Tax must not have more than 4");
        }

        @Test
        void trailingZerosAreNotExtraPrecision() {
            assertThat(line("p1", "1.500000", 1).getUnitPrice()).isEqualByComparingTo("1.5");
        }

        private void assertRejected(Runnable construction, String reason) {
            assertThatThrownBy(construction::run)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(reason);
        }
    }

    @Nested
    @DisplayName("transitionTo")
    class Transitions {

        @ParameterizedTest(name = "{0} -> {1}")
        @MethodSource("com.ecommerce.order.domain.OrderStatusTest#legalMoves")
        void everyLegalTransitionAddsExactlyOneMatchingEvent(OrderStatus from, OrderStatus to) {
            Order order = orderIn(from);
            List<OrderEvent> before = List.copyOf(order.getEvents());

            // The type is arbitrary: transitionTo records it without judging it.
            order.transitionTo(to, OrderEventType.PAYMENT_FAILED, "because");

            assertThat(order.getStatus()).isEqualTo(to);
            assertThat(order.getEvents()).hasSize(before.size() + 1).startsWith(
                    before.toArray(OrderEvent[]::new));
            OrderEvent added = order.getEvents().getLast();
            assertThat(added.getFromStatus()).isEqualTo(from);
            assertThat(added.getToStatus()).isEqualTo(to);
            assertThat(added.getEventType()).isEqualTo(OrderEventType.PAYMENT_FAILED);
            assertThat(added.getDetail()).isEqualTo("because");
        }

        @ParameterizedTest(name = "{0} -> {1}")
        @MethodSource("com.ecommerce.order.domain.OrderStatusTest#illegalMoves")
        void everyRefusedTransitionChangesNeitherStatusNorHistory(OrderStatus from, OrderStatus to) {
            Order order = orderIn(from);
            List<OrderEvent> before = List.copyOf(order.getEvents());

            assertThatThrownBy(() -> order.transitionTo(to, OrderEventType.SHIPPED, "no"))
                    .isInstanceOfSatisfying(IllegalOrderTransitionException.class, e -> {
                        assertThat(e.getFrom()).isEqualTo(from);
                        assertThat(e.getTo()).isEqualTo(to);
                    });

            assertThat(order.getStatus()).isEqualTo(from);
            assertThat(order.getEvents()).isEqualTo(before);
        }

        /** An order walked to {@code target} through legal moves only. */
        private Order orderIn(OrderStatus target) {
            List<OrderStatus> path = switch (target) {
                case PENDING -> List.of();
                case CANCELLED, FAILED -> List.of(target);
                case STOCK_RESERVED, PAID, CONFIRMED, SHIPPED, DELIVERED ->
                        List.of(OrderStatus.STOCK_RESERVED, OrderStatus.PAID, OrderStatus.CONFIRMED,
                                OrderStatus.SHIPPED, OrderStatus.DELIVERED);
            };
            Order order = order(line("p1", "10.00", 1));
            for (OrderStatus next : path) {
                order.transitionTo(next, OrderEventType.ORDER_PLACED, null);
                if (next == target) {
                    break;
                }
            }
            return order;
        }

        @Test
        void anOverlongDetailIsCutToFitRatherThanFailingTheTransition() {
            Order order = order(line("p1", "10.00", 1));

            order.transitionTo(OrderStatus.FAILED, OrderEventType.TIMED_OUT, "x".repeat(1001));

            assertThat(order.getStatus()).isEqualTo(OrderStatus.FAILED);
            assertThat(order.getEvents().get(1).getDetail()).isEqualTo("x".repeat(1000));
        }

        @Test
        void historyCannotBeChangedFromOutside() {
            Order order = order(line("p1", "10.00", 1));

            assertThatThrownBy(() -> order.getEvents().clear())
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> order.getItems().clear())
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    void orderNumbersMatchTheFormatAndFitTheColumn() {
        // 23:30 on New Year's Eve in New York is already the next year in UTC.
        Instant placedAt = Instant.parse("2027-01-01T04:30:00Z");

        for (int i = 0; i < 1000; i++) {
            assertThat(OrderNumbers.next(placedAt))
                    .matches("ORD-2027-[A-HJKMNP-Z2-9]{8}")
                    .hasSizeLessThanOrEqualTo(20);
        }
        assertThat(order(line("p1", "1", 1)).getOrderNumber())
                .matches("ORD-\\d{4}-[A-HJKMNP-Z2-9]{8}");
    }

    @Test
    void personalDataStaysOutOfToString() {
        Order order = order(line("p1", "1", 1));

        assertThat(order.getShippingAddress().toString()).doesNotContain("Ada", "Analytical", "N1 9GU");
        assertThat(order.toString()).doesNotContain("ada@example.com", "Ada", "Analytical");
    }
}
