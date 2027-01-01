package com.ecommerce.order.gateway;

import java.util.UUID;

/**
 * inventory-service's answer to a request for stock. A shortage is a result, not an
 * exception: it is expected traffic, and the compiler makes the caller handle it.
 */
public sealed interface ReservationResult {

    /** @param reservationId needed later to commit or release the stock */
    record Reserved(UUID reservationId) implements ReservationResult {
    }

    /** Short of stock, unknown SKU, or too much contention. Only the reason tells which. */
    record Refused(String reason) implements ReservationResult {
    }
}
