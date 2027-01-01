package com.ecommerce.gateway;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The routes in the real {@code application.yml}, read as a file.
 *
 * <p>{@link ApiGatewayApplicationTests} cannot see them: the test profile replaces the whole
 * list with routes of its own.
 *
 * <p>Verified by breaking: each test failed when the orders route was removed, a reservations
 * route was added, and {@code Method=GET} was taken off payments.
 */
class RouteTableTest {

    private static final List<String> PREDICATES = new ArrayList<>();

    @BeforeAll
    static void readRoutes() throws IOException {
        for (PropertySource<?> source : new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))) {
            EnumerablePropertySource<?> properties = (EnumerablePropertySource<?>) source;
            for (String name : properties.getPropertyNames()) {
                if (name.contains(".routes[") && name.contains(".predicates[")) {
                    PREDICATES.add(routeOf(name) + " " + properties.getProperty(name));
                }
            }
        }
    }

    /** {@code ...routes[4].predicates[0]} becomes {@code routes[4]}. */
    private static String routeOf(String name) {
        return name.substring(name.indexOf("routes["), name.indexOf(".predicates["));
    }

    @Test
    void ordersAreRouted() {
        assertEquals(1, PREDICATES.stream().filter(p -> p.endsWith("Path=/api/orders/**")).count(),
                PREDICATES::toString);
    }

    /** A browser that could reserve stock could hold it without ever ordering. */
    @Test
    void reservationsAreNeverRouted() {
        assertTrue(PREDICATES.stream().noneMatch(p -> p.contains("/api/reservations")
                || p.endsWith("Path=/api/**") || p.endsWith("Path=/**")), PREDICATES::toString);
    }

    /** Authorize, capture and void belong to checkout. */
    @Test
    void paymentsAreReadOnly() {
        String route = PREDICATES.stream().filter(p -> p.endsWith("Path=/api/payments/**"))
                .findFirst().orElseThrow().split(" ")[0];
        assertTrue(PREDICATES.contains(route + " Method=GET"), PREDICATES::toString);
    }
}
