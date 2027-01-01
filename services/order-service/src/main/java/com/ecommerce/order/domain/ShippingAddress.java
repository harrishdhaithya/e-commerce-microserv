package com.ecommerce.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * Where the order goes, <strong>copied</strong> at checkout.
 *
 * <p>Not a reference to customer-service's address. An order records what was agreed at a
 * point in time; with a reference, editing your address next month would silently rewrite
 * last month's orders. A record, and every column {@code updatable = false}, so the copy
 * cannot drift either.
 */
@Embeddable
public record ShippingAddress(
        @Column(name = "ship_recipient_name", nullable = false, updatable = false, length = 200)
        String recipientName,

        @Column(name = "ship_line1", nullable = false, updatable = false, length = 200)
        String line1,

        @Column(name = "ship_line2", updatable = false, length = 200)
        String line2,

        @Column(name = "ship_city", nullable = false, updatable = false, length = 120)
        String city,

        @Column(name = "ship_region", updatable = false, length = 120)
        String region,

        @Column(name = "ship_postal_code", nullable = false, updatable = false, length = 20)
        String postalCode,

        @Column(name = "ship_country_code", nullable = false, updatable = false, length = 2)
        String countryCode) {

    /**
     * Withholds the contents. The generated {@code toString} would print a customer's
     * name and home address into any log line that mentions this object.
     */
    @Override
    public String toString() {
        return "ShippingAddress[redacted]";
    }
}
