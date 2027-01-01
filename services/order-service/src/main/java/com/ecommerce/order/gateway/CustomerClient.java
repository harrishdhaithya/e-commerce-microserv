package com.ecommerce.order.gateway;

import com.ecommerce.order.config.OrderProperties;
import com.ecommerce.order.domain.ShippingAddress;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * The customer's addresses, in customer-service.
 *
 * <p>Sends the <strong>customer's</strong> token, so customer-service decides whether the
 * address is theirs. Nobody can ship to an address by guessing its id.
 */
@Component
public class CustomerClient {

    private final Downstream customers;

    public CustomerClient(OrderProperties properties, ClientHttpRequestFactory requestFactory,
                          ObjectMapper json) {
        this.customers = new Downstream(
                "customer-service", properties.customerBaseUrl(), requestFactory, json);
    }

    /**
     * One of the customer's addresses, ready to be copied onto an order. Empty if it does
     * not exist or belongs to someone else; customer-service does not say which.
     *
     * <p>The only {@code GET} here, so the only call the HTTP client may resend.
     */
    public Optional<ShippingAddress> findAddress(String customerToken, UUID addressId) {
        Downstream.Answer answer = customers.send(() -> customerToken, HttpMethod.GET,
                "/api/customers/me/addresses/{id}", null, addressId);
        if (answer.is(404)) {
            return Optional.empty();
        }
        // The names match customer-service's response, and nothing else in it is needed.
        return Optional.of(answer.require(ShippingAddress.class, CustomerClient::isComplete));
    }

    private static boolean isComplete(ShippingAddress address) {
        return address.recipientName() != null && address.line1() != null
                && address.city() != null && address.postalCode() != null
                && address.countryCode() != null;
    }
}
