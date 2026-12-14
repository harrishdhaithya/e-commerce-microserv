package com.ecommerce.payment;

import com.ecommerce.payment.config.PaymentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Does the context start, and does the schema match the mappings?
 *
 * <p>More load-bearing than it looks. Starting the context runs Flyway against a fresh
 * in-memory database and then has Hibernate validate every entity against the
 * resulting schema ({@code ddl-auto: validate}), so a column renamed in a migration
 * but not in the entity fails here rather than on the first request that touches it.
 */
@SpringBootTest
@ActiveProfiles("test")
class PaymentServiceApplicationTests {

    @Autowired
    private PaymentProperties properties;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void contextLoadsAndSchemaMatchesTheEntities() {
        // Reaching this line means Flyway migrated and Hibernate validated.
        Integer payments = jdbc.queryForObject("SELECT COUNT(*) FROM payments", Integer.class);
        Integer attempts = jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_attempts", Integer.class);

        // Zero, not three: the test profile loads db/migration only, so the dev seed
        // is absent and no test can accidentally pass on a demo row.
        assertEquals(0, payments);
        assertEquals(0, attempts);
    }

    @Test
    void propertiesBind() {
        assertTrue(properties.supports("USD"));
        assertTrue(properties.supports("usd"), "currency check must be case-insensitive");
        assertTrue(properties.supports("EUR"));
        assertTrue(properties.supports("GBP"));
    }

    @Test
    void unsupportedCurrenciesAreRejectedAndNullIsSafe() {
        assertTrue(!properties.supports("JPY"));
        assertTrue(!properties.supports(null));
    }

    @Test
    void refundTablesAreDeliberatelyAbsent() {
        // The spec describes a refunds table; it is not built, because refunds are not
        // on the checkout path and void is the saga's compensation step. This asserts
        // the omission is a decision rather than a forgotten migration — if refunds
        // ever land, this test is the one that should be deleted on purpose.
        assertEquals(0, countTables("REFUNDS"));

        // Same for the outbox: Phase 3, with the code that fills it.
        assertEquals(0, countTables("OUTBOX"));
        assertEquals(0, countTables("PROCESSED_EVENTS"));
    }

    private int countTables(String name) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?",
                Integer.class, name);
        return count == null ? 0 : count;
    }
}
