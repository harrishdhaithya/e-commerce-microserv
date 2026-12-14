package com.ecommerce.payment.api;

import com.ecommerce.common.web.CorrelationIdFilter;
import com.ecommerce.payment.api.dto.AttemptResponse;
import com.ecommerce.payment.api.dto.AuthorizeRequest;
import com.ecommerce.payment.api.dto.PaymentResponse;
import com.ecommerce.payment.domain.Payment;
import com.ecommerce.payment.domain.PaymentDeclinedException;
import com.ecommerce.payment.gateway.GatewayUnavailableException;
import com.ecommerce.payment.service.AuthorizeCommand;
import com.ecommerce.payment.service.PaymentOutcome;
import com.ecommerce.payment.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;
import java.util.UUID;

/**
 * Payments.
 *
 * <p><strong>The three write endpoints must not be routed publicly.</strong> They are
 * called by {@code order-service}, not by browsers: a client able to authorize or void
 * directly could take money or release a hold on someone else's order. Each requires
 * {@code ADMIN} until Phase 3 introduces real service-to-service credentials — the
 * same interim posture as inventory's reservation endpoints.
 *
 * <p>This class is also where gateway outcomes become status codes, and that placement
 * is deliberate rather than convenient. {@link PaymentService} returns a
 * {@link PaymentOutcome} and commits; the mapping below throws <em>after</em> that
 * commit, so the {@code payment_attempts} row explaining a decline survives the 402.
 * Throwing inside the service would roll it back.
 */
@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments", description = "Authorization and capture against a simulated gateway")
public class PaymentController {

    private final PaymentService service;

    public PaymentController(PaymentService service) {
        this.service = service;
    }

    @PostMapping("/authorize")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Hold funds for an order. 402 if declined, 504 if the gateway "
            + "did not answer")
    public ResponseEntity<PaymentResponse> authorize(@Valid @RequestBody AuthorizeRequest request,
                                                     HttpServletRequest httpRequest,
                                                     UriComponentsBuilder uriBuilder) {
        PaymentOutcome outcome = service.authorize(new AuthorizeCommand(
                request.orderId(),
                request.customerId(),
                request.amount(),
                request.currency(),
                request.methodType(),
                request.idempotencyKey(),
                CorrelationIdFilter.current(httpRequest)));

        PaymentResponse body = translate(outcome);

        // 200 on a replay, 201 on a fresh authorization. A retried request did not
        // create anything, and saying it did would make the caller's Location header
        // a lie about which request produced the resource.
        if (outcome.replayed()) {
            return ResponseEntity.ok(body);
        }
        return ResponseEntity
                .created(uriBuilder.path("/api/payments/{id}").buildAndExpand(body.id()).toUri())
                .body(body);
    }

    @PostMapping("/{id}/capture")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Take funds previously held. 409 unless the payment is AUTHORIZED")
    public PaymentResponse capture(@PathVariable UUID id, HttpServletRequest httpRequest) {
        return translate(service.capture(id, CorrelationIdFilter.current(httpRequest)));
    }

    @PostMapping("/{id}/void")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Release funds previously held. The saga's compensation step")
    public PaymentResponse voidAuthorization(@PathVariable UUID id,
                                             HttpServletRequest httpRequest) {
        return translate(service.voidAuthorization(id, CorrelationIdFilter.current(httpRequest)));
    }

    @GetMapping("/{id}")
    @Operation(summary = "One payment. Customers see only their own")
    public PaymentResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                               Authentication authentication) {
        return PaymentResponse.from(
                requireVisible(service.requirePayment(id), jwt, authentication));
    }

    @GetMapping
    @Operation(summary = "The payment for an order. Customers see only their own")
    public PaymentResponse getByOrder(@RequestParam String orderId,
                                      @AuthenticationPrincipal Jwt jwt,
                                      Authentication authentication) {
        return PaymentResponse.from(
                requireVisible(service.requireByOrderId(orderId), jwt, authentication));
    }

    @GetMapping("/{id}/attempts")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Every gateway interaction, oldest first")
    public List<AttemptResponse> attempts(@PathVariable UUID id) {
        return service.attemptsFor(id).stream().map(AttemptResponse::from).toList();
    }

    /**
     * Turns a gateway outcome into a response, or into the exception that carries the
     * right status code.
     *
     * <p>Runs after the service transaction has committed, which is the point: the
     * attempt row recording the decline is already durable by the time this throws.
     */
    private PaymentResponse translate(PaymentOutcome outcome) {
        return switch (outcome.outcome()) {
            case SUCCESS -> PaymentResponse.from(outcome.payment());

            // 402. A business outcome, not a defect.
            case DECLINED -> throw new PaymentDeclinedException(outcome.declineReason());

            // 504. The payment stays PENDING because nobody refused anything, and a
            // retry carrying the same idempotency key is the correct next move.
            case TIMEOUT -> throw new GatewayUnavailableException(
                    "Gateway did not answer for payment " + outcome.payment().getPublicId());
            case ERROR -> throw new GatewayUnavailableException(
                    "Gateway error for payment " + outcome.payment().getPublicId());
        };
    }

    /**
     * Ownership, from the token rather than from a parameter.
     *
     * <p>A customer may read only their own payments; {@code ADMIN} reads any. Taking
     * the owner from a query parameter would turn every payment in the system into a
     * guessable URL.
     */
    private Payment requireVisible(Payment payment, Jwt jwt, Authentication authentication) {
        boolean admin = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(granted -> granted.getAuthority().equals("ROLE_ADMIN"));

        if (admin || (jwt != null && payment.isOwnedBy(jwt.getSubject()))) {
            return payment;
        }
        // AccessDeniedException, not a 404: SecurityExceptionHandler turns it into a
        // 403 with no detail, so nothing about the payment leaks either way.
        throw new AccessDeniedException("Not your payment");
    }
}
