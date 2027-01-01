package com.ecommerce.order.gateway;

import com.ecommerce.order.config.OrderProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Stock reservations, in inventory-service.
 *
 * <p>Sends this service's <strong>own</strong> token: the endpoints require {@code ADMIN},
 * because a customer able to reserve stock could hold it without ordering.
 */
@Component
public class InventoryClient {

    private final Downstream inventory;
    private final ServiceTokens tokens;

    InventoryClient(OrderProperties properties, ClientHttpRequestFactory requestFactory,
                    ObjectMapper json, ServiceTokens tokens) {
        this.inventory = new Downstream(
                "inventory-service", properties.inventoryBaseUrl(), requestFactory, json);
        this.tokens = tokens;
    }

    /**
     * Holds stock for one line of an order.
     *
     * <p>If this throws {@link DownstreamUnavailableException}, stock may be held under a
     * reservation id nobody received. Only inventory's own expiry returns it.
     */
    public ReservationResult reserve(UUID orderId, String sku, int quantity) {
        Downstream.Answer answer = inventory.send(tokens::current, HttpMethod.POST,
                "/api/reservations", new ReserveBody(orderId, sku, quantity));
        if (answer.is(409) || answer.is(404)) {
            return new ReservationResult.Refused(answer.message());
        }
        return new ReservationResult.Reserved(
                answer.require(ReservationBody.class, body -> body.id() != null).id());
    }

    /** Payment succeeded: the held stock leaves inventory for good. */
    public void commit(UUID reservationId) {
        inventory.send(tokens::current, HttpMethod.POST,
                "/api/reservations/{id}/commit", null, reservationId).requireDone();
    }

    /** The order will not happen: the held stock goes back on sale. */
    public void release(UUID reservationId) {
        inventory.send(tokens::current, HttpMethod.DELETE,
                "/api/reservations/{id}", null, reservationId).requireDone();
    }

    private record ReserveBody(UUID orderId, String sku, int quantity) {
    }

    private record ReservationBody(UUID id) {
    }
}
