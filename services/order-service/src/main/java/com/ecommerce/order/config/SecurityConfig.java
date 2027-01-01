package com.ecommerce.order.config;

import com.ecommerce.common.web.ApiError;
import com.ecommerce.common.web.CorrelationIdFilter;
import com.ecommerce.order.domain.IllegalOrderTransitionException;
import com.ecommerce.order.gateway.DownstreamRejectedException;
import com.ecommerce.order.gateway.DownstreamUnavailableException;
import com.ecommerce.order.service.CheckoutRefusedException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

/**
 * Nothing here is public: every order belongs to somebody, so everything beyond health,
 * info and the API docs needs a token.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           JwtAuthenticationConverter jwtAuthenticationConverter)
            throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html")
                        .permitAll()
                        .requestMatchers("/h2-console/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt ->
                        jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)))
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()));

        return http.build();
    }

    /**
     * Order outcomes that are not faults, mapped to 409 and 422, and failed calls to other
     * services, mapped to 503 and 502.
     *
     * <p>Ordered ahead of {@code GlobalExceptionHandler}, whose catch-all would otherwise
     * turn them all into a 500. {@code @Order} here is Spring's annotation, not the entity.
     */
    @RestControllerAdvice
    @Order(Ordered.HIGHEST_PRECEDENCE + 10)
    static class OrderExceptionHandler {

        private static final Logger log = LoggerFactory.getLogger(OrderExceptionHandler.class);

        /** 409 — the caller's view of the order is stale or wrong. */
        @ExceptionHandler(IllegalOrderTransitionException.class)
        ResponseEntity<ApiError> illegalTransition(IllegalOrderTransitionException ex,
                                                   HttpServletRequest request) {
            return body(HttpStatus.CONFLICT, ex.getMessage(), request);
        }

        /**
         * 409 — two requests changed the same order at once and the version column caught
         * the loser. Nothing retries: the winner may have moved the order somewhere the
         * loser's change no longer makes sense, such as cancelling it.
         */
        @ExceptionHandler(OptimisticLockingFailureException.class)
        ResponseEntity<ApiError> concurrentModification(OptimisticLockingFailureException ex,
                                                        HttpServletRequest request) {
            log.info("Concurrent modification rejected on {}", request.getRequestURI());
            return body(HttpStatus.CONFLICT,
                    "The order was modified concurrently; re-read it and retry if still needed",
                    request);
        }

        /** 422 — the cart, the address or the account has to change before this can be ordered. */
        @ExceptionHandler(CheckoutRefusedException.class)
        ResponseEntity<ApiError> checkoutRefused(CheckoutRefusedException ex,
                                                 HttpServletRequest request) {
            log.info("Checkout refused: {}", ex.getMessage());
            HttpStatus status = HttpStatus.UNPROCESSABLE_ENTITY;
            return ResponseEntity.status(status).body(
                    new ApiError(Instant.now(), status.value(), status.getReasonPhrase(),
                            ex.getMessage(), request.getRequestURI(),
                            CorrelationIdFilter.current(request), ex.getViolations()));
        }

        /**
         * 503 — another service gave no usable answer, so nobody knows whether the work
         * happened. The message says so without naming the service or its error; those
         * were logged where the call failed.
         */
        @ExceptionHandler(DownstreamUnavailableException.class)
        ResponseEntity<ApiError> downstreamUnavailable(DownstreamUnavailableException ex,
                                                       HttpServletRequest request) {
            return body(HttpStatus.SERVICE_UNAVAILABLE,
                    "A service needed for this request did not answer, so its outcome is unknown",
                    request);
        }

        /** 502 — another service answered, and refused what this one asked of it. */
        @ExceptionHandler(DownstreamRejectedException.class)
        ResponseEntity<ApiError> downstreamRejected(DownstreamRejectedException ex,
                                                    HttpServletRequest request) {
            return body(HttpStatus.BAD_GATEWAY,
                    "A service needed for this request refused to process it", request);
        }

        private ResponseEntity<ApiError> body(HttpStatus status, String message,
                                              HttpServletRequest request) {
            return ResponseEntity.status(status).body(
                    ApiError.of(status.value(), status.getReasonPhrase(), message,
                            request.getRequestURI(), CorrelationIdFilter.current(request)));
        }
    }
}
