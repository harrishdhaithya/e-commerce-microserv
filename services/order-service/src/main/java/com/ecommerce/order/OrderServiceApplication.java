package com.ecommerce.order;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Orders and, from the next slice, checkout.
 *
 * <p>No {@code @EnableRetry} and no {@code @EnableScheduling}, deliberately. The Phase 2
 * checkout is synchronous and fragile on purpose, and the scheduled saga timeout arrives
 * in Phase 3 with the saga it belongs to.
 */
@SpringBootApplication
public class OrderServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
