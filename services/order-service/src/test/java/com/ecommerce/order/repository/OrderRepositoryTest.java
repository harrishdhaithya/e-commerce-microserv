package com.ecommerce.order.repository;

import com.ecommerce.order.OrderFixtures;
import com.ecommerce.order.domain.Order;
import com.ecommerce.order.domain.OrderEvent;
import com.ecommerce.order.domain.OrderEventType;
import com.ecommerce.order.domain.OrderItem;
import com.ecommerce.order.domain.OrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

import static com.ecommerce.order.OrderFixtures.line;
import static com.ecommerce.order.OrderFixtures.order;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * An order survives a round trip.
 *
 * <p>The tests are not {@code @Transactional}: saving and reloading in one transaction
 * would return the same object from Hibernate's cache and prove nothing.
 */
@SpringBootTest
@ActiveProfiles("test")
class OrderRepositoryTest {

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

    /**
     * Verified by breaking it: with the events ordered by {@code occurredAt} instead of
     * {@code id}, they come back in the reverse order and this fails.
     */
    @Test
    void reloadsWithLinesAddressAndEventsInIdOrder() {
        Order placed = order("5.00", "0.0001", line("p1", "19.9999", 3), line("p2", "10", 1));
        placed.transitionTo(OrderStatus.STOCK_RESERVED, OrderEventType.STOCK_RESERVED, "res-1");
        placed.transitionTo(OrderStatus.CANCELLED, OrderEventType.PAYMENT_FAILED, "declined");
        orders.save(placed);

        // Make the timestamps run backwards, so that ordering by time gives a different
        // answer from ordering by id.
        List<Long> ids = jdbc.queryForList("SELECT id FROM order_events ORDER BY id", Long.class);
        for (int i = 0; i < ids.size(); i++) {
            jdbc.update("UPDATE order_events SET occurred_at = ? WHERE id = ?",
                    java.sql.Timestamp.valueOf("2026-01-0" + (9 - i) + " 00:00:00"), ids.get(i));
        }

        tx.executeWithoutResult(status -> {
            Order found = orders.findByPublicId(placed.getPublicId()).orElseThrow();

            assertThat(found).isNotSameAs(placed);
            assertThat(found.getOrderNumber()).isEqualTo(placed.getOrderNumber());
            assertThat(found.getCustomerId()).isEqualTo("sub-customer");
            assertThat(found.getCustomerEmail()).isEqualTo("ada@example.com");
            assertThat(found.getCurrency()).isEqualTo("USD");
            assertThat(found.getStatus()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(found.getSubtotal()).isEqualByComparingTo("69.9997");
            assertThat(found.getShippingCost()).isEqualByComparingTo("5");
            assertThat(found.getTaxAmount()).isEqualByComparingTo("0.0001");
            assertThat(found.getTotal()).isEqualByComparingTo("74.9998");
            assertThat(found.getShippingAddress()).isEqualTo(OrderFixtures.address());

            assertThat(found.getItems()).extracting(OrderItem::getProductId)
                    .containsExactly("p1", "p2");
            OrderItem first = found.getItems().get(0);
            assertThat(first.getSku()).isEqualTo("SKU-p1");
            assertThat(first.getProductName()).isEqualTo("Product p1");
            assertThat(first.getQuantity()).isEqualTo(3);
            assertThat(first.getUnitPrice()).isEqualByComparingTo("19.9999");
            assertThat(first.getLineTotal()).isEqualByComparingTo("59.9997");

            assertThat(found.getEvents()).extracting(OrderEvent::getId).containsExactlyElementsOf(ids);
            assertThat(found.getEvents()).extracting(OrderEvent::getToStatus).containsExactly(
                    OrderStatus.PENDING, OrderStatus.STOCK_RESERVED, OrderStatus.CANCELLED);
            assertThat(found.getEvents().get(2).getDetail()).isEqualTo("declined");
        });
    }

    /**
     * Saving a detached order goes through {@code merge}. Verified by breaking it: without
     * {@code CascadeType.MERGE} on {@code Order.events}, the save fails because the new
     * event is inserted with a null {@code order_id}.
     */
    @Test
    void savingADetachedOrderKeepsTheEventWithTheStatus() {
        Order placed = orders.save(order(line("p1", "10", 1)));
        Order detached = tx.execute(status -> {
            Order found = orders.findByPublicId(placed.getPublicId()).orElseThrow();
            found.getEvents().size();
            found.getItems().size();
            return found;
        });

        detached.transitionTo(OrderStatus.CANCELLED, OrderEventType.CANCELLED_BY_CUSTOMER, null);
        orders.save(detached);

        assertThat(jdbc.queryForObject("SELECT status FROM orders", String.class))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForList("SELECT event_type FROM order_events ORDER BY id", String.class))
                .containsExactly("ORDER_PLACED", "CANCELLED_BY_CUSTOMER");
    }

    @Test
    void anUnknownPublicIdFindsNothing() {
        assertThat(orders.findByPublicId(UUID.randomUUID())).isEmpty();
    }
}
