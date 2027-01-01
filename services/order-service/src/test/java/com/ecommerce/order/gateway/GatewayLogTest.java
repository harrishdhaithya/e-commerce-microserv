package com.ecommerce.order.gateway;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * What the log says about a call, and what it must never say.
 *
 * <p><strong>Verified by breaking it:</strong> with a DEBUG line added that printed the bearer
 * token, {@code noCallEverLogsACredential} failed.
 * With the field names left out, the validation test found only "Validation failed"; with
 * the whole {@code violations} logged, it found the quoted value. With Jackson's exception
 * attached as the cause, {@code anUnreadableBodyIsQuotedNeitherInTheLogNorInTheException}
 * failed on the stack trace.
 * With Spring's exception attached to a failed login, 5 of the 6 cases found the token in
 * the stack trace. With its message used as the reason instead, the three error statuses did.
 */
class GatewayLogTest extends GatewayTestBase {

    private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();
    private final AppenderBase<ILoggingEvent> capture = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            events.add(event);
        }
    };
    private Level previous;

    @BeforeEach
    void captureEverything() {
        previous = root.getLevel();
        capture.setContext(root.getLoggerContext());
        capture.start();
        root.addAppender(capture);
        root.setLevel(Level.DEBUG);
    }

    @AfterEach
    void restoreLogging() {
        root.setLevel(previous);
        root.detachAppender(capture);
    }

    @Test
    void noCallEverLogsACredential() {
        for (Call call : Call.values()) {
            call.stub.replyWith(StubServer.json(200, call.success));
            call.on(clients);
            for (StubServer.Reply failure : List.of(
                    StubServer.drop(),
                    StubServer.json(200, "not json"),
                    StubServer.error(500, "broken"),
                    StubServer.error(401, "who are you"))) {
                call.stub.replyWith(failure);
                catchThrowable(() -> call.on(clients));
            }
        }

        // Without these, the test would pass if nothing had been captured at all. The
        // second is Spring's own DEBUG output about the same calls.
        assertThat(lines()).anyMatch(line -> line.contains("No usable answer from cart-service"));
        assertThat(events).anyMatch(event -> event.getLevel() == Level.DEBUG
                && event.getLoggerName().startsWith("org.springframework.web.client"));
        assertThat(KEYCLOAK.received()).as("the service did log in").isNotEmpty();

        assertThat(lines()).noneMatch(line -> line.contains(CUSTOMER_TOKEN)
                || line.contains(SERVICE_TOKEN)
                || line.contains("order-service-dev-secret"));
    }

    /** ERROR means somebody must fix this service. Nothing else may use it. */
    @ParameterizedTest
    @CsvSource({"400,ERROR", "401,ERROR", "403,ERROR", "404,WARN", "409,WARN"})
    void aRejectionIsLoggedOnceWithTheServicesOwnMessage(int status, String level) {
        INVENTORY.replyWith(StubServer.error(status, "already EXPIRED"));

        catchThrowable(() -> clients.inventory().commit(RESERVATION_ID));

        assertThat(ours()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.valueOf(level));
            assertThat(event.getFormattedMessage())
                    .contains("inventory-service", String.valueOf(status), "already EXPIRED");
        });
    }

    /** "Validation failed" alone would not say which of our fields was wrong. */
    @Test
    void aValidationErrorIsLoggedWithTheFieldNamesOnly() {
        INVENTORY.replyWith(StubServer.json(400, """
                {"timestamp":"2026-09-19T12:00:00Z","status":400,"error":"Bad Request",
                 "message":"Validation failed","path":"/api/reservations","correlationId":"c-1",
                 "violations":[{"field":"sku","message":"must not be SECRET-VALUE"},
                               {"field":"quantity","message":"must be at least 1"}]}"""));

        Throwable thrown = catchThrowable(() -> Call.RESERVE.on(clients));

        assertThat(thrown).isInstanceOf(DownstreamRejectedException.class);
        assertThat(ours()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).contains("Validation failed [sku, quantity]");
        });
        assertThat(lines()).noneMatch(line -> line.contains("SECRET-VALUE"));
        assertThat(ThrowableProxyUtil.asString(new ThrowableProxy(thrown)))
                .doesNotContain("SECRET-VALUE");
    }

    /**
     * Jackson quotes what it could not read, so its exception must not travel with ours:
     * anyone who later logs the stack trace would print part of a customer's address.
     */
    @Test
    void anUnreadableBodyIsQuotedNeitherInTheLogNorInTheException() {
        CUSTOMER.replyWith(StubServer.json(200, "Lovelace, 1 Analytical Way"));

        Throwable thrown = catchThrowable(() -> Call.FIND_ADDRESS.on(clients));

        assertThat(thrown).isInstanceOf(DownstreamUnavailableException.class)
                .hasMessageContaining("unreadable body, JsonParseException");
        // The whole stack trace, with every cause, as a log would print it.
        assertThat(ThrowableProxyUtil.asString(new ThrowableProxy(thrown)))
                .doesNotContain("Lovelace");
        assertThat(ours()).hasSize(1);
        assertThat(lines()).noneMatch(line -> line.contains("Lovelace"));
    }

    /**
     * Spring's exceptions quote the response of a failed login, in the message for an
     * error status and in a cause for an unreadable body. That response may hold a token.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            200 | LEAKED91BC                                       | HttpMessageNotReadableException
            200 | {"access_token":LEAKED91BC}                      | HttpMessageNotReadableException
            200 | {"access_token":"LEAKED91BC","expires_in":[1]}   | HttpMessageNotReadableException
            400 | {"error":"invalid_scope","error_description":"LEAKED91BC"} | invalid_scope
            401 | {"error":"invalid_client","token":"LEAKED91BC"}  | status 401
            500 | LEAKED91BC                                       | status 500
            """)
    void aFailedLoginSaysWhyWithoutQuotingTheResponse(int status, String body, String reason) {
        KEYCLOAK.replyWith(StubServer.json(status, body));

        Throwable thrown = catchThrowable(() -> Call.COMMIT.on(clients));

        assertThat(thrown).isInstanceOf(DownstreamUnavailableException.class)
                .hasMessageContaining("no service token")
                .hasMessageContaining(reason);
        assertThat(ThrowableProxyUtil.asString(new ThrowableProxy(thrown)))
                .doesNotContain("LEAKED91BC");
        assertThat(ours()).hasSize(1);
        // Every logger, so this covers Spring's own DEBUG output as well.
        assertThat(lines()).noneMatch(line -> line.contains("LEAKED91BC"));
    }

    @Test
    void noAnswerIsLoggedOnceAsAWarning() {
        PAYMENT.replyWith(StubServer.error(504, "Gateway did not answer"));

        catchThrowable(() -> clients.payment().capture(PAYMENT_ID));

        assertThat(ours()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .contains("payment-service", "504", "Gateway did not answer");
        });
    }

    /** A shortage and a decline are expected traffic. */
    @Test
    void anExpectedNoIsNotLoggedAsAProblem() {
        INVENTORY.replyWith(StubServer.error(409, "Only 1 left"));
        PAYMENT.replyWith(StubServer.error(402, "Payment declined"));

        Call.RESERVE.on(clients);
        Call.AUTHORIZE.on(clients);

        assertThat(ours()).isEmpty();
    }

    private List<ILoggingEvent> ours() {
        return events.stream()
                .filter(event -> event.getLoggerName().startsWith("com.ecommerce.order"))
                .toList();
    }

    private List<String> lines() {
        return events.stream()
                .map(event -> event.getFormattedMessage()
                        + (event.getThrowableProxy() == null
                        ? "" : ThrowableProxyUtil.asString(event.getThrowableProxy())))
                .toList();
    }
}
