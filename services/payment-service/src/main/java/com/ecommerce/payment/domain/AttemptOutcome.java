package com.ecommerce.payment.domain;

/**
 * What came back.
 *
 * <p>{@code DECLINED} and {@code ERROR} are deliberately distinct. A decline is the
 * issuer saying no — expected traffic, and retrying it is pointless. An error is the
 * gateway failing to answer, which is worth retrying and is a different conversation
 * with whoever is on call.
 */
public enum AttemptOutcome {
    SUCCESS,
    DECLINED,
    ERROR,
    TIMEOUT
}
