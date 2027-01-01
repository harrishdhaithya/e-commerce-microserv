package com.ecommerce.cart.service;

import com.ecommerce.cart.config.CartProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings.Redirects;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Optional;

/**
 * Reads product details from catalog-service.
 *
 * <p>The first cross-service call in this project, and a deliberately synchronous one:
 * a shopper adding to their cart needs the name and price now, and a failure means
 * "could not add" rather than lost work. That is exactly the read path PLAN.md section
 * 1 reserves REST for.
 *
 * <p>Two things this class must get right:
 *
 * <ul>
 *   <li><strong>A timeout on every call.</strong> An untimed call is how one slow
 *       service exhausts another's threads and takes the whole platform down with it.
 *       Configured via {@code cart.catalog-timeout}, default 2s.</li>
 *   <li><strong>Distinguish "not for sale" from "no answer".</strong> Only a 404 or an
 *       explicit {@code active: false} means a product cannot be bought. Anything else
 *       that is not a complete product is an outage, and reporting the two identically
 *       makes both undiagnosable.</li>
 * </ul>
 *
 * <p>A circuit breaker belongs here too, and arrives with Resilience4j in Phase 3.
 * Until then a timeout is the only thing standing between a slow catalog and a
 * hanging cart.
 */
@Component
public class CatalogClient {

    private static final Logger log = LoggerFactory.getLogger(CatalogClient.class);

    private final RestClient restClient;

    public CatalogClient(RestTemplateBuilder builder, CartProperties properties) {
        this.restClient = RestClient.builder()
                .baseUrl(properties.catalogBaseUrl())
                .requestFactory(builder
                        .connectTimeout(properties.catalogTimeout())
                        .readTimeout(properties.catalogTimeout())
                        // A followed redirect would hide the 3xx behind whatever
                        // answered at the other end.
                        .redirects(Redirects.DONT_FOLLOW)
                        .buildRequestFactory())
                .build();
    }

    /**
     * Fetches a product, or empty if it is not for sale: the catalog does not know it, or
     * has discontinued it. Neither can be bought, so callers need not tell them apart.
     *
     * @throws CatalogUnavailableException if the catalog gave no usable answer, which is a
     *                                    different problem from a product not for sale
     */
    public Optional<CatalogProduct> findProduct(String productId) {
        try {
            // exchange, not retrieve: the status has to be judged before the body is read.
            // Reading a 404's ApiError as a product yields one whose fields are all null.
            return restClient.get()
                    .uri("/api/products/{id}", productId)
                    .exchange((request, response) -> read(productId, response));
        } catch (RestClientException e) {
            // Timeout, connection refused, unreadable body: the catalog is not answering.
            // Never report this as "product not found".
            throw unavailable(productId, e.getMessage(), e);
        }
    }

    private static Optional<CatalogProduct> read(String productId,
                                                 ConvertibleClientHttpResponse response)
            throws IOException {
        int status = response.getStatusCode().value();
        if (status == HttpStatus.NOT_FOUND.value()) {
            return Optional.empty();
        }
        if (status != HttpStatus.OK.value()) {
            throw unavailable(productId, "status " + status, null);
        }

        ProductAnswer answer = response.bodyTo(ProductAnswer.class);
        if (answer == null || !answer.isComplete()) {
            throw unavailable(productId, "incomplete body", null);
        }
        return answer.active() ? Optional.of(answer.toProduct()) : Optional.empty();
    }

    private static CatalogUnavailableException unavailable(String productId, String reason,
                                                           Throwable cause) {
        log.warn("No usable answer from catalog-service for product {}: {}", productId, reason);
        return new CatalogUnavailableException(
                "Could not reach the product catalog. Please try again.", cause);
    }

    /**
     * The catalog's answer as it arrives, before anything in it is trusted.
     *
     * <p>Mirrors catalog-service's {@code ProductResponse} but only the fields used here.
     * Spring's JSON converter ignores the rest, so a field added there breaks nothing.
     *
     * @param active boxed on purpose. A catalog that predates the field leaves it out, and
     *               a primitive would read that as {@code false}: every product in the
     *               store would look discontinued
     */
    private record ProductAnswer(
            String id,
            String sku,
            String name,
            BigDecimal price,
            String imageUrl,
            Boolean active) {

        /** Jackson fills a missing field with null, which would surface later as another bug. */
        boolean isComplete() {
            return id != null && price != null && active != null;
        }

        CatalogProduct toProduct() {
            return new CatalogProduct(id, sku, name, price, imageUrl);
        }
    }

    /** A product that is for sale, with the fields a cart line copies. */
    public record CatalogProduct(
            String id,
            String sku,
            String name,
            BigDecimal price,
            String imageUrl) {
    }

    /** The catalog gave no usable answer. Distinct from a product not being for sale. */
    public static class CatalogUnavailableException extends RuntimeException {
        public CatalogUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
