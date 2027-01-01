package com.ecommerce.order.gateway;

import java.math.BigDecimal;
import java.util.List;

/**
 * A cart as checkout needs it, and what changed since the customer last saw it.
 *
 * <p>Only the fields order-service uses, so a field added to cart-service breaks nothing.
 *
 * @param valid whether {@code issues} is empty, as cart-service reports it
 */
public record CartValidation(Boolean valid, List<Issue> issues, Cart cart) {

    public record Cart(String currency, List<Line> items) {
    }

    public record Line(
            String productId,
            String sku,
            String productName,
            BigDecimal unitPrice,
            Integer quantity) {

        private boolean isComplete() {
            return productId != null && sku != null && productName != null
                    && unitPrice != null && quantity != null;
        }
    }

    /** The prices are null when the product is {@code UNAVAILABLE}. */
    public record Issue(
            String productId,
            String productName,
            Type type,
            BigDecimal oldPrice,
            BigDecimal newPrice) {

        public enum Type {
            PRICE_CHANGED,
            UNAVAILABLE
        }

        /** Everything the customer is told about the change. */
        private boolean isComplete() {
            return productId != null && productName != null && type != null
                    && (type != Type.PRICE_CHANGED || (oldPrice != null && newPrice != null));
        }
    }

    boolean isComplete() {
        return valid != null
                && issues != null
                && issues.stream().allMatch(issue -> issue != null && issue.isComplete())
                && cart != null
                && cart.currency() != null
                && cart.items() != null
                && cart.items().stream().allMatch(line -> line != null && line.isComplete());
    }
}
