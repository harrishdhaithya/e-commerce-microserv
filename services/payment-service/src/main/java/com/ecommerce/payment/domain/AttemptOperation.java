package com.ecommerce.payment.domain;

/** What was asked of the gateway. */
public enum AttemptOperation {
    AUTHORIZE,
    CAPTURE,
    VOID
}
