package com.ecommerce.order;

import com.ecommerce.order.domain.Order;
import com.ecommerce.order.domain.OrderItem;
import com.ecommerce.order.domain.ShippingAddress;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;

/** Valid orders for tests that care about something else. */
public final class OrderFixtures {

    private OrderFixtures() {
    }

    public static ShippingAddress address() {
        return new ShippingAddress("Ada Lovelace", "12 Analytical Way", "Flat 3",
                "London", "Greater London", "N1 9GU", "GB");
    }

    public static OrderItem line(String productId, String unitPrice, int quantity) {
        return new OrderItem(productId, "SKU-" + productId, "Product " + productId,
                new BigDecimal(unitPrice), quantity);
    }

    public static Order order(OrderItem... lines) {
        return order("5.00", "1.50", lines);
    }

    public static Order order(String shippingCost, String tax, OrderItem... lines) {
        return new Order("sub-customer", "ada@example.com", "USD", address(), List.of(lines),
                new BigDecimal(shippingCost), new BigDecimal(tax));
    }

    /** By SQL, because the domain deliberately cannot delete an order. Children first. */
    public static void deleteAll(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM order_events");
        jdbc.update("DELETE FROM order_items");
        jdbc.update("DELETE FROM orders");
    }
}
