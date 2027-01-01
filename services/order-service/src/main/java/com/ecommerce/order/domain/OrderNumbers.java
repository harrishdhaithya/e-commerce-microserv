package com.ecommerce.order.domain;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * Generates the number a customer reads out to support, e.g. {@code ORD-2026-7KQ2MXPA}.
 *
 * <p>Random rather than sequential: a sequence tells anyone who orders twice how much was
 * sold in between. With about 850 billion values a year, a collision is left to the
 * unique constraint instead of being checked for here.
 */
final class OrderNumbers {

    /** No 0/O or 1/I/L, which are easily confused when read aloud or copied by hand. */
    static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

    private static final int SUFFIX_LENGTH = 8;
    private static final SecureRandom RANDOM = new SecureRandom();

    private OrderNumbers() {
    }

    static String next(Instant placedAt) {
        StringBuilder number = new StringBuilder("ORD-")
                .append(placedAt.atZone(ZoneOffset.UTC).getYear())
                .append('-');
        for (int i = 0; i < SUFFIX_LENGTH; i++) {
            number.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return number.toString();
    }
}
