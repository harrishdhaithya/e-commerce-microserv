package com.ecommerce.payment;

import com.ecommerce.payment.config.PaymentProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Payment authorization and capture against a simulated gateway.
 *
 * <p>No {@code @EnableScheduling} and no {@code @EnableRetry}, deliberately. Nothing
 * here sweeps or retries: resolving a payment left {@code PENDING} by an unanswered
 * gateway call is the saga's job in order-service, and a scheduled job here would be
 * a second component racing to repair the same order from a position of less
 * knowledge.
 */
@SpringBootApplication
@EnableConfigurationProperties(PaymentProperties.class)
public class PaymentServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentServiceApplication.class, args);
    }
}
