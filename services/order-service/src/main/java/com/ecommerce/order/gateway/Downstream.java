package com.ecommerce.order.gateway;

import com.ecommerce.common.web.CorrelationIdFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * One neighbouring service, and the single place that decides what its answer means.
 *
 * <p>Every call ends in exactly one of three ways: <strong>yes</strong>,
 * <strong>no</strong>, or <strong>no answer</strong>. {@link #send} turns everything that
 * is not an answer into {@link DownstreamUnavailableException}; the client then reads the
 * {@link Answer}.
 *
 * <p>Nothing here retries, and nothing should: Phase 2 is fragile on purpose.
 *
 * <p>Failures are logged here, where the other service's message is known, and tokens
 * never are.
 */
class Downstream {

    private static final Logger log = LoggerFactory.getLogger(Downstream.class);

    private final String service;
    private final RestClient restClient;
    private final ObjectMapper json;

    Downstream(String service, String baseUrl, ClientHttpRequestFactory requestFactory,
               ObjectMapper json) {
        this.service = service;
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
        this.json = json;
    }

    /**
     * Sends one request, once.
     *
     * @param token supplied lazily, because fetching the service token can itself fail
     * @param body  the JSON body, or null for none
     * @throws DownstreamUnavailableException if there was no answer: no token, no
     *                                        connection, a timeout, or a status other
     *                                        than {@code 2xx} and {@code 4xx}
     */
    Answer send(Supplier<String> token, HttpMethod method, String path, Object body,
                Object... pathVariables) {
        String call = method + " " + path;
        String bearer = fetch(token, call);

        RestClient.RequestBodySpec request = restClient.method(method)
                .uri(path, pathVariables)
                .headers(headers -> headers.setBearerAuth(bearer))
                .header(CorrelationIdFilter.HEADER, correlationId());
        if (body != null) {
            request.body(body);
        }

        Answer answer;
        try {
            answer = request.exchange((sent, response) -> read(call, response));
        } catch (RestClientException e) {
            throw unavailable(call, e.getMessage(), e);
        }
        if (!answer.isSuccess() && !answer.isRefusal()) {
            throw unavailable(call, "status " + answer.status + ", " + answer.detail(), null);
        }
        return answer;
    }

    private String fetch(Supplier<String> token, String call) {
        try {
            return token.get();
        } catch (OAuth2AuthorizationException e) {
            // Neither its message nor the exception itself: both can quote Keycloak's
            // response, which may hold a token.
            throw unavailable(call, "no service token, " + describe(e), null);
        }
    }

    /** The OAuth2 error code and the status or the kind of failure, quoting no response. */
    private static String describe(OAuth2AuthorizationException e) {
        String code = e.getError().getErrorCode();
        for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof RestClientResponseException answered) {
                return code + ", status " + answered.getStatusCode().value();
            }
            if (cause instanceof RestClientException && cause.getCause() != null) {
                return code + ", " + cause.getCause().getClass().getSimpleName();
            }
        }
        return code;
    }

    /**
     * Keeps the status even if the body cannot be read: a {@code 409} is still a refusal,
     * and a commit that answered {@code 200} still happened.
     */
    private Answer read(String call, ClientHttpResponse response) throws IOException {
        int status = response.getStatusCode().value();
        try {
            return new Answer(call, status, response.getBody().readAllBytes(), null);
        } catch (IOException e) {
            return new Answer(call, status, new byte[0], e);
        }
    }

    /** The current request's id, or a new one outside a request. */
    private static String correlationId() {
        String current = MDC.get(CorrelationIdFilter.MDC_KEY);
        return current != null ? current : UUID.randomUUID().toString();
    }

    private DownstreamUnavailableException unavailable(String call, String reason, Throwable cause) {
        log.warn("No usable answer from {} to {}: {}", service, call, reason);
        return new DownstreamUnavailableException(service, reason, cause);
    }

    /** A {@code 2xx} or a {@code 4xx}. */
    class Answer {

        private final String call;
        private final int status;
        private final byte[] body;
        private final IOException bodyFailure;

        private Answer(String call, int status, byte[] body, IOException bodyFailure) {
            this.call = call;
            this.status = status;
            this.body = body;
            this.bodyFailure = bodyFailure;
        }

        boolean is(int expected) {
            return status == expected;
        }

        private boolean isSuccess() {
            return status >= 200 && status < 300;
        }

        private boolean isRefusal() {
            return status >= 400 && status < 500;
        }

        /** For calls whose yes is just "done": any {@code 2xx}, whatever the body. */
        void requireDone() {
            if (!isSuccess()) {
                throw rejected();
            }
        }

        /**
         * The body of a success.
         *
         * @param complete whether every field this service relies on is there. Jackson
         *                 fills a missing field with null, which would otherwise surface
         *                 much later as somebody else's bug.
         */
        <T> T require(Class<T> type, Predicate<T> complete) {
            requireDone();
            if (bodyFailure != null) {
                throw unavailable(call, "the body broke off", bodyFailure);
            }
            T value;
            try {
                value = json.readValue(body, type);
            } catch (IOException e) {
                // Not passed on as the cause: Jackson's message quotes the body, which may
                // hold personal data, and a stack trace would print it.
                throw unavailable(call, "unreadable body, " + e.getClass().getSimpleName(), null);
            }
            if (value == null || !complete.test(value)) {
                throw unavailable(call, "incomplete body", null);
            }
            return value;
        }

        /** What the other service said, or for the log that it said nothing readable. */
        String message() {
            return statedReason().orElse("no reason given by " + service);
        }

        /** What the other service said, for text a customer may see. */
        Optional<String> statedReason() {
            try {
                JsonNode message = json.readTree(body).path("message");
                if (message.isTextual() && !message.textValue().isBlank()) {
                    return Optional.of(message.textValue());
                }
            } catch (IOException e) {
                // Not an ApiError. The status has already said what matters.
            }
            return Optional.empty();
        }

        /**
         * The message for the log, with the names of any fields that failed validation.
         * Without them a {@code 400} says only "Validation failed". Names only: the text
         * beside each one is written by the other service and could quote the value.
         */
        private String detail() {
            try {
                List<String> fields = json.readTree(body).path("violations").findValuesAsText("field");
                return fields.isEmpty() ? message() : message() + " " + fields;
            } catch (IOException e) {
                return message();
            }
        }

        /**
         * A refusal the caller did not expect. {@code 400}, {@code 401} and {@code 403}
         * mean this service has a defect; anything else, such as a reservation that has
         * already expired, is a matter of timing.
         */
        private DownstreamRejectedException rejected() {
            boolean ourDefect = status == 400 || status == 401 || status == 403;
            log.atLevel(ourDefect ? Level.ERROR : Level.WARN)
                    .log("{} rejected {} with {}: {}", service, call, status, detail());
            return new DownstreamRejectedException(service, status, detail());
        }
    }
}
