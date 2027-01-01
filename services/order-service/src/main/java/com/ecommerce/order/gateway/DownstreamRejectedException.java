package com.ecommerce.order.gateway;

/**
 * Another service answered, and refused: this one asked wrongly, or too late.
 *
 * <p>Different from a shortage or a decline, which are ordinary answers and come back as
 * results.
 *
 * <p>The message is for the log. Customers get a fixed one.
 */
public class DownstreamRejectedException extends RuntimeException {

    private final String service;
    private final int status;

    public DownstreamRejectedException(String service, int status, String message) {
        super("%s answered %d: %s".formatted(service, status, message));
        this.service = service;
        this.status = status;
    }

    public String getService() {
        return service;
    }

    /** The status the other service returned, not the one the customer sees. */
    public int getStatus() {
        return status;
    }
}
