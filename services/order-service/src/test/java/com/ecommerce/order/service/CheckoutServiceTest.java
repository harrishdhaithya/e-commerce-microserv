package com.ecommerce.order.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** The prices in a refusal, exactly. The acceptance tests check only that they appear. */
class CheckoutServiceTest {

    @ParameterizedTest
    @CsvSource({"179.0000,179.00", "4.5000,4.50", "100,100.00", "0.0000,0.00", "0.0050,0.005",
            "24.5051,24.5051"})
    void aPriceHasAtLeastTwoDecimalsAndIsNeverRounded(BigDecimal price, String shown) {
        assertThat(CheckoutService.display(price)).isEqualTo(shown);
    }
}
