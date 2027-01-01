package com.ecommerce.order.api;

import com.ecommerce.common.web.PagedResponse;
import com.ecommerce.order.api.dto.OrderResponse;
import com.ecommerce.order.api.dto.OrderSummaryResponse;
import com.ecommerce.order.api.dto.PlaceOrderRequest;
import com.ecommerce.order.service.CheckoutService;
import com.ecommerce.order.service.OrderQueryService;
import com.ecommerce.order.service.Shopper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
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

import java.net.URI;
import java.util.UUID;

/**
 * The caller's orders. Whose they are always comes from the token.
 *
 * <p>The role checks are on the service methods, not here.
 */
@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Checkout and order history")
public class OrderController {

    /** Hard ceiling on page size, so a client cannot ask for the whole table. */
    private static final int MAX_PAGE_SIZE = 100;

    /** Past this, the row to start from no longer fits an int, and Spring Data throws. */
    private static final int MAX_PAGE = Integer.MAX_VALUE / MAX_PAGE_SIZE;

    private final CheckoutService checkout;
    private final OrderQueryService orders;

    public OrderController(CheckoutService checkout, OrderQueryService orders) {
        this.checkout = checkout;
        this.orders = orders;
    }

    /**
     * {@code 202} although the work is finished: Phase 3 makes it asynchronous, and clients
     * that already read {@code status} will not have to change.
     *
     * <p>The {@code Location} is relative, unlike in the other services. An absolute one is
     * built from the request, which behind the gateway could name an internal host.
     */
    @PostMapping
    @Operation(summary = "Order what is in the cart. Read the status: a declined payment is "
            + "also a 202, with a CANCELLED order")
    public ResponseEntity<OrderResponse> place(@AuthenticationPrincipal Jwt jwt,
                                               @Valid @RequestBody PlaceOrderRequest request) {
        OrderResponse order = checkout.checkout(Shopper.from(jwt), request.addressId());
        return ResponseEntity.accepted()
                .location(URI.create("/api/orders/" + order.id()))
                .body(order);
    }

    @GetMapping
    @Operation(summary = "Your own orders, newest first")
    public PagedResponse<OrderSummaryResponse> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") @Min(0) @Max(MAX_PAGE) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(MAX_PAGE_SIZE) int size) {
        return orders.list(jwt.getSubject(), page, size);
    }

    @GetMapping("/{id}")
    @Operation(summary = "One order with its lines and history. Customers see only their own")
    public OrderResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt,
                             Authentication authentication) {
        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(granted -> granted.getAuthority().equals("ROLE_ADMIN"));
        return orders.get(id, jwt.getSubject(), admin);
    }
}
