package com.ecommerce.order.gateway;

import com.ecommerce.order.config.OrderProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.stereotype.Component;


/**
 * The customer's cart, in cart-service.
 *
 * <p>Sends the <strong>customer's</strong> token, because cart-service finds the cart from
 * its {@code sub}. With the service token it would answer about an empty cart belonging to
 * order-service.
 */
@Component
public class CartClient {

    private final Downstream cart;

    public CartClient(OrderProperties properties, ClientHttpRequestFactory requestFactory,
                      ObjectMapper json) {
        this.cart = new Downstream("cart-service", properties.cartBaseUrl(), requestFactory, json);
    }

    /**
     * Re-checks the cart against the live catalog and returns it with whatever changed.
     *
     * <p>Not a read, despite the name: cart-service also updates the cart to the current
     * prices, so a second call reports no price change.
     */
    public CartValidation validate(String customerToken) {
        return cart.send(() -> customerToken, HttpMethod.POST, "/api/cart/validate", null)
                .require(CartValidation.class, CartValidation::isComplete);
    }

    /** Empties the cart. */
    public void clear(String customerToken) {
        cart.send(() -> customerToken, HttpMethod.DELETE, "/api/cart", null).requireDone();
    }
}
