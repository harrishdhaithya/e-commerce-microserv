package com.ecommerce.order.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Where the neighbours are and how long to wait for them, bound from {@code order.*}.
 *
 * <p>Validated, because a missing timeout would not fail: it would silently mean "wait
 * forever".
 *
 * @param connectTimeout how long to wait for a connection
 * @param readTimeout    how long to wait for the whole response
 */
@ConfigurationProperties(prefix = "order")
@Validated
public record OrderProperties(
        @NotBlank String cartBaseUrl,
        @NotBlank String customerBaseUrl,
        @NotBlank String inventoryBaseUrl,
        @NotBlank String paymentBaseUrl,
        @NotNull Duration connectTimeout,
        @NotNull Duration readTimeout) {
}
