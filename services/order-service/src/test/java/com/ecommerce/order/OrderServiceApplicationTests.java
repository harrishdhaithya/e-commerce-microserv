package com.ecommerce.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Does the context start, and does the schema match the mappings?
 *
 * <p>Starting the context runs Flyway against a fresh in-memory database and then has
 * Hibernate validate every entity against the result, so a column renamed in the
 * migration but not in the entity fails here.
 */
@SpringBootTest
@ActiveProfiles("test")
class OrderServiceApplicationTests {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void contextLoadsAndSchemaMatchesTheEntities() {
        // Asserting the tables exist as well keeps the absence checks below honest: it
        // proves countTables can find a table that is there.
        assertEquals(1, countTables("ORDERS"));
        assertEquals(1, countTables("ORDER_ITEMS"));
        assertEquals(1, countTables("ORDER_EVENTS"));
    }

    @Test
    void phase3SchemaIsDeliberatelyAbsent() {
        // Phase 3 adds these with the code that fills them. Delete this test on purpose
        // when that happens.
        assertEquals(0, countTables("OUTBOX"));
        assertEquals(0, countTables("PROCESSED_EVENTS"));
        assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
                WHERE TABLE_NAME = 'ORDERS' AND COLUMN_NAME = 'SAGA_DEADLINE'""", Integer.class));
    }

    private int countTables(String name) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?",
                Integer.class, name);
        return count == null ? 0 : count;
    }
}
