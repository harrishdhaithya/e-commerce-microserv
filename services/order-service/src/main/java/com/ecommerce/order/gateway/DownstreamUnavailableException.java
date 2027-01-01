package com.ecommerce.order.gateway;

/**
 * Another service gave no usable answer: no connection, a timeout, a {@code 5xx}, or a
 * success nobody can read.
 *
 * <p><strong>The outcome is unknown, not failed.</strong> A reservation whose response
 * timed out may well be holding stock. This case is why Phase 3 exists.
 *
 * <p>The message is for the log. Customers get a fixed one.
 */
public class DownstreamUnavailableException extends RuntimeException {

    private final String service;

    public DownstreamUnavailableException(String service, String message, Throwable cause) {
        super("%s: %s".formatted(service, message), cause);
        this.service = service;
    }

    public String getService() {
        return service;
    }
}
