package com.ecommerce.order.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The state machine, exhaustively: all 64 pairs of statuses, no Spring.
 *
 * <p>The legal moves are written out again here rather than read from
 * {@link OrderStatus#allowedNext()}, which would only compare the enum with itself. A new
 * status makes the pair count wrong until somebody decides where it may go.
 */
class OrderStatusTest {

    private record Move(OrderStatus from, OrderStatus to) {
    }

    private static final List<Move> LEGAL = List.of(
            new Move(OrderStatus.PENDING, OrderStatus.STOCK_RESERVED),
            new Move(OrderStatus.PENDING, OrderStatus.CANCELLED),
            new Move(OrderStatus.PENDING, OrderStatus.FAILED),
            new Move(OrderStatus.STOCK_RESERVED, OrderStatus.PAID),
            new Move(OrderStatus.STOCK_RESERVED, OrderStatus.CANCELLED),
            new Move(OrderStatus.STOCK_RESERVED, OrderStatus.FAILED),
            new Move(OrderStatus.PAID, OrderStatus.CONFIRMED),
            new Move(OrderStatus.CONFIRMED, OrderStatus.SHIPPED),
            new Move(OrderStatus.SHIPPED, OrderStatus.DELIVERED));

    static Stream<Arguments> legalMoves() {
        return LEGAL.stream().map(m -> Arguments.of(m.from(), m.to()));
    }

    static Stream<Arguments> illegalMoves() {
        return Arrays.stream(OrderStatus.values())
                .flatMap(from -> Arrays.stream(OrderStatus.values()).map(to -> new Move(from, to)))
                .filter(move -> !LEGAL.contains(move))
                .map(m -> Arguments.of(m.from(), m.to()));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("legalMoves")
    void legalMoveIsAllowed(OrderStatus from, OrderStatus to) {
        assertTrue(from.canMoveTo(to));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("illegalMoves")
    void everyOtherMoveIsRefused(OrderStatus from, OrderStatus to) {
        assertFalse(from.canMoveTo(to));
    }

    @Test
    void nineMovesAreLegalAndFiftyFiveAreNot() {
        assertEquals(9, legalMoves().count());
        assertEquals(55, illegalMoves().count());
    }

    @Test
    void onlyDeliveredCancelledAndFailedAreTerminal() {
        Set<OrderStatus> terminal = EnumSet.noneOf(OrderStatus.class);
        for (OrderStatus status : OrderStatus.values()) {
            if (status.isTerminal()) {
                terminal.add(status);
            }
        }
        assertEquals(EnumSet.of(OrderStatus.DELIVERED, OrderStatus.CANCELLED, OrderStatus.FAILED),
                terminal);
    }
}
