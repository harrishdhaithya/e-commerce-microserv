package com.ecommerce.order.api.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * Turn the caller's cart into an order.
 *
 * <p>Only where to send it. Lines and prices come from the cart and the owner from the token:
 * accepting either here would let a caller choose what they pay, or who does.
 */
public record PlaceOrderRequest(@NotNull UUID addressId) {
}
