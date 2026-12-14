package com.ecommerce.payment.config;

import com.ecommerce.common.web.ApiError;
import com.ecommerce.common.web.CorrelationIdFilter;
import com.ecommerce.payment.domain.IllegalPaymentTransitionException;
import com.ecommerce.payment.domain.PaymentDeclinedException;
import com.ecommerce.payment.gateway.GatewayUnavailableException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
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

/**
 * Nothing here is public.
 *
 * <p>The opposite posture to catalog and inventory, which expose reads to anonymous
 * storefront visitors. Every payment belongs to somebody, so every endpoint
 * authenticates and most require {@code ADMIN}.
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
     * Payment outcomes that are not faults, mapped to the statuses that say so.
     *
     * <p>Ordered ahead of {@code GlobalExceptionHandler}. Its
     * {@code @ExceptionHandler(Exception.class)} would otherwise catch every one of
     * these and return 500 — the same shadowing that turned authorization denials into
     * 500s before {@code SecurityExceptionHandler} existed, and shortages into 500s
     * before inventory's handler. Third time on this project; the tests below are what
     * keep it fixed.
     */
    @RestControllerAdvice
    @Order(Ordered.HIGHEST_PRECEDENCE + 10)
    static class PaymentExceptionHandler {

        private static final Logger log = LoggerFactory.getLogger(PaymentExceptionHandler.class);

        /**
         * 402, and logged at INFO.
         *
         * <p>A decline is expected traffic. The saga cancels the order and the customer
         * is told; nobody is paged. Logging this at ERROR is how a payment service ends
         * up with an alert channel everyone mutes.
         */
        @ExceptionHandler(PaymentDeclinedException.class)
        ResponseEntity<ApiError> declined(PaymentDeclinedException ex, HttpServletRequest request) {
            log.info("Payment declined: {}", ex.getReason());
            return body(HttpStatus.PAYMENT_REQUIRED, ex.getMessage(), request);
        }

        /** 409 — the caller's view of the payment is stale or wrong. */
        @ExceptionHandler(IllegalPaymentTransitionException.class)
        ResponseEntity<ApiError> illegalTransition(IllegalPaymentTransitionException ex,
                                                   HttpServletRequest request) {
            return body(HttpStatus.CONFLICT, ex.getMessage(), request);
        }

        /** 504 — the outcome is unknown, so a retry with the same key is correct. */
        @ExceptionHandler(GatewayUnavailableException.class)
        ResponseEntity<ApiError> gatewayDown(GatewayUnavailableException ex,
                                             HttpServletRequest request) {
            log.warn("Payment gateway did not answer: {}", ex.getMessage());
            return body(HttpStatus.GATEWAY_TIMEOUT, ex.getMessage(), request);
        }

        /**
         * 409 — two authorizes for one order raced, and the database settled it.
         *
         * <p>Without this, a genuine race returns 500. The unique constraints on
         * {@code order_id} and {@code idempotency_key} are the real guard against
         * double payment precisely because they hold when application-level checks
         * interleave, so the violation they raise has to be translated rather than
         * treated as a defect.
         */
        @ExceptionHandler(DataIntegrityViolationException.class)
        ResponseEntity<ApiError> duplicate(DataIntegrityViolationException ex,
                                           HttpServletRequest request) {
            log.info("Rejected duplicate payment write: {}", ex.getMostSpecificCause().getMessage());
            return body(HttpStatus.CONFLICT,
                    "A payment already exists for this order or idempotency key", request);
        }

        /**
         * 409 — two requests changed the same payment at once and the version column
         * caught the loser.
         *
         * <p>Unlike inventory, nothing here retries. A contended reserve is worth
         * retrying because the caller wants <em>any</em> unit of stock and a fresh
         * read may still find one. Two concurrent captures of one payment are not
         * like that: the winner already took the money, so retrying the loser would
         * either take it twice or do nothing. 409 tells the caller the truth, which is
         * that somebody else got there first.
         */
        @ExceptionHandler(OptimisticLockingFailureException.class)
        ResponseEntity<ApiError> concurrentModification(OptimisticLockingFailureException ex,
                                                        HttpServletRequest request) {
            log.info("Concurrent modification rejected on {}", request.getRequestURI());
            return body(HttpStatus.CONFLICT,
                    "The payment was modified concurrently; re-read it and retry if still needed",
                    request);
        }

        private ResponseEntity<ApiError> body(HttpStatus status, String message,
                                              HttpServletRequest request) {
            return ResponseEntity.status(status).body(
                    ApiError.of(status.value(), status.getReasonPhrase(), message,
                            request.getRequestURI(), CorrelationIdFilter.current(request)));
        }
    }
}
