package com.ecommerce.order.service;

import com.ecommerce.common.web.ApiError.FieldViolation;

import java.util.List;

/**
 * This cart cannot become an order as it stands. Nothing was saved, reserved or charged.
 *
 * <p>Maps to 422: the request was well formed, and what is wrong is something the customer
 * can change. Once an order exists, a refusal is a {@code CANCELLED} order instead.
 */
public class CheckoutRefusedException extends RuntimeException {

    private final List<FieldViolation> violations;

    public CheckoutRefusedException(String message) {
        this(message, List.of());
    }

    /** @param violations one per product at fault, with the product id as the field */
    public CheckoutRefusedException(String message, List<FieldViolation> violations) {
        super(message);
        this.violations = List.copyOf(violations);
    }

    public List<FieldViolation> getViolations() {
        return violations;
    }
}
