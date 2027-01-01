package com.ecommerce.order.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Normalises amounts to the scale of the {@code NUMERIC(19,4)} columns they are stored in. */
final class Money {

    private static final int SCALE = 4;

    private Money() {
    }

    /**
     * Returns {@code amount} at scale 4, or throws if it is missing, negative or needs
     * more than 4 decimal places.
     *
     * <p>Never rounds. A rounded price is a different price, and nobody would be told.
     * The {@link ArithmeticException} from {@code setScale} is translated because the
     * shared handler would turn it into a 500, when the fault is in the input.
     */
    static BigDecimal nonNegative(BigDecimal amount, String name) {
        if (amount == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        if (amount.signum() < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
        try {
            return amount.setScale(SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(
                    name + " must not have more than " + SCALE + " decimal places", e);
        }
    }
}
