package com.ecommerce.order.repository;

import com.ecommerce.order.OrderFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the database refuses on its own, whatever the code does.
 *
 * <p>Written in SQL because the domain cannot produce these rows. Every test first inserts
 * a valid row, then one that differs only in the value under test, and checks the
 * <em>name</em> of the constraint that refused it. Otherwise a forgotten {@code NOT NULL}
 * column would pass these tests for the wrong reason.
 *
 * <p><strong>Verified by breaking it:</strong> each of the ten constraints was removed
 * from the migration in turn. Every time, exactly one test failed - the one for that
 * constraint - because the bad row was accepted ("Expecting code to raise a throwable").
 */
@SpringBootTest
@ActiveProfiles("test")
class OrderSchemaConstraintTest {

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        OrderFixtures.deleteAll(jdbc);
    }

    // ------------------------------------------------------------------- checks

    @Test
    void aTotalThatDoesNotAddUpIsRefused() {
        insertOrder(validOrder());
        assertRefusedBy("ck_orders_total_adds_up",
                () -> insertOrder(with(validOrder(), "total", "13.0001")));
    }

    @Test
    void aNegativeShippingCostIsRefused() {
        insertOrder(validOrder());
        // The total moves too, so that only the sign is wrong.
        assertRefusedBy("ck_orders_shipping_cost", () -> insertOrder(
                with(with(validOrder(), "shipping_cost", "-2"), "total", "9")));
    }

    @Test
    void aNegativeTaxIsRefused() {
        insertOrder(validOrder());
        assertRefusedBy("ck_orders_tax_amount", () -> insertOrder(
                with(with(validOrder(), "tax_amount", "-1"), "total", "11")));
    }

    @Test
    void aTotalOfZeroIsRefused() {
        insertOrder(validOrder());
        Map<String, Object> free = validOrder();
        for (String column : new String[] {"subtotal", "shipping_cost", "tax_amount", "total"}) {
            with(free, column, "0");
        }
        assertRefusedBy("ck_orders_total_positive", () -> insertOrder(free));
    }

    @Test
    void aLineTotalThatIsNotPriceTimesQuantityIsRefused() {
        long orderId = insertOrder(validOrder());
        insertItem(validItem(orderId));
        assertRefusedBy("ck_order_items_line_total",
                () -> insertItem(with(validItem(orderId), "line_total", "10.0001")));
    }

    @Test
    void aQuantityOfZeroIsRefused() {
        long orderId = insertOrder(validOrder());
        // A free line, because zero of a priced product also breaks the line total and
        // this test would then not depend on the quantity check alone.
        insertItem(freeItem(orderId));
        Map<String, Object> none = freeItem(orderId);
        none.put("quantity", 0);
        assertRefusedBy("ck_order_items_quantity", () -> insertItem(none));
    }

    @Test
    void aNegativeUnitPriceIsRefused() {
        long orderId = insertOrder(validOrder());
        insertItem(validItem(orderId));
        assertRefusedBy("ck_order_items_unit_price", () -> insertItem(
                with(with(validItem(orderId), "unit_price", "-5"), "line_total", "-10")));
    }

    // ----------------------------------------------------------------- uniques

    @Test
    void aDuplicatePublicIdIsRefused() {
        Map<String, Object> first = validOrder();
        insertOrder(first);
        Map<String, Object> second = validOrder();
        second.put("public_id", first.get("public_id"));
        assertRefusedBy("uq_orders_public_id", () -> insertOrder(second));
    }

    @Test
    void aDuplicateOrderNumberIsRefused() {
        Map<String, Object> first = validOrder();
        insertOrder(first);
        Map<String, Object> second = validOrder();
        second.put("order_number", first.get("order_number"));
        assertRefusedBy("uq_orders_order_number", () -> insertOrder(second));
    }

    @Test
    void aSecondLineForTheSameProductIsRefused() {
        long orderId = insertOrder(validOrder());
        Map<String, Object> first = validItem(orderId);
        insertItem(first);
        Map<String, Object> second = validItem(orderId);
        second.put("product_id", first.get("product_id"));
        assertRefusedBy("uq_order_items_product", () -> insertItem(second));

        // The same product on another order is fine.
        second.put("order_id", insertOrder(validOrder()));
        insertItem(second);
    }

    // ------------------------------------------------------------------ helpers

    private static void assertRefusedBy(String constraint, Runnable insert) {
        assertThatThrownBy(insert::run)
                .isInstanceOfSatisfying(DataIntegrityViolationException.class, e ->
                        // H2 upper-cases names and adds an index suffix to unique ones.
                        assertThat(e.getMostSpecificCause().getMessage())
                                .containsIgnoringCase(constraint));
    }

    private static Map<String, Object> with(Map<String, Object> row, String column, String amount) {
        row.put(column, new BigDecimal(amount));
        return row;
    }

    /** 10 + 2 + 1 = 13, with unique values that never collide between calls. */
    private static Map<String, Object> validOrder() {
        Map<String, Object> row = new HashMap<>();
        String unique = UUID.randomUUID().toString();
        row.put("public_id", unique);
        row.put("order_number", unique.substring(0, 20));
        row.put("customer_id", "sub-customer");
        row.put("customer_email", "ada@example.com");
        row.put("status", "PENDING");
        row.put("currency", "USD");
        row.put("ship_recipient_name", "Ada Lovelace");
        row.put("ship_line1", "12 Analytical Way");
        row.put("ship_city", "London");
        row.put("ship_postal_code", "N1 9GU");
        row.put("ship_country_code", "GB");
        row.put("placed_at", LocalDateTime.of(2026, 1, 1, 0, 0));
        row.put("updated_at", LocalDateTime.of(2026, 1, 1, 0, 0));
        row.put("version", 0);
        with(row, "subtotal", "10");
        with(row, "shipping_cost", "2");
        with(row, "tax_amount", "1");
        return with(row, "total", "13");
    }

    /** 2 x 5 = 10. */
    private static Map<String, Object> validItem(long orderId) {
        Map<String, Object> row = new HashMap<>();
        row.put("order_id", orderId);
        row.put("product_id", UUID.randomUUID().toString());
        row.put("sku", "SKU-1");
        row.put("product_name", "Product");
        row.put("quantity", 2);
        with(row, "unit_price", "5");
        return with(row, "line_total", "10");
    }

    private static Map<String, Object> freeItem(long orderId) {
        return with(with(validItem(orderId), "unit_price", "0"), "line_total", "0");
    }

    private long insertOrder(Map<String, Object> row) {
        return new SimpleJdbcInsert(jdbc).withTableName("orders")
                .usingColumns(row.keySet().toArray(String[]::new))
                .usingGeneratedKeyColumns("id")
                .executeAndReturnKey(row).longValue();
    }

    private void insertItem(Map<String, Object> row) {
        new SimpleJdbcInsert(jdbc).withTableName("order_items")
                .usingColumns(row.keySet().toArray(String[]::new))
                .execute(row);
    }
}
