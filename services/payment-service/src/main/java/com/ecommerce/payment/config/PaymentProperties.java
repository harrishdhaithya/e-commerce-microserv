package com.ecommerce.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Set;

/**
 * Tunables.
 *
 * <p>Both fields are read from Java, so unlike inventory's properties record there is
 * no annotation resolving them behind this type's back.
 *
 * @param gatewayDelay        artificial latency the simulated gateway adds to every
 *                            call. Zero in dev and in tests, so the suite stays in
 *                            milliseconds; raise it to exercise timeouts and, in
 *                            Phase 3, circuit breakers.
 * @param supportedCurrencies currencies this service will accept. A closed set rather
 *                            than free text: an order priced in one currency and
 *                            authorized in another is a silent, expensive bug, and a
 *                            400 is a much better outcome than a reconciliation
 *                            mystery.
 */
@ConfigurationProperties(prefix = "payment")
public record PaymentProperties(Duration gatewayDelay, Set<String> supportedCurrencies) {

    public boolean supports(String currency) {
        return currency != null && supportedCurrencies.contains(currency.toUpperCase());
    }
}
