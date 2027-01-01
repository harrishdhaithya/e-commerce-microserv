package com.ecommerce.order.gateway;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import com.ecommerce.order.OrderFixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What a checkout leaves in the log. The answer to the customer cannot show any of this: a
 * cart that was not emptied looks like success, and a refusal withholds inventory's reason.
 *
 * <p>In this package for its stubs.
 *
 * <p><strong>Verified by breaking it:</strong> with the cart's warning lowered to DEBUG, the
 * first test found no event. With inventory's reason left out of the message, the second
 * failed. With {@code OrderResponse.Address} printing its contents, the third failed.
 */
class CheckoutLogTest extends GatewayTestBase {

    private static final String EMAIL = "ada@example.com";

    private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    private final Logger web = (Logger) LoggerFactory.getLogger("org.springframework.web");
    private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();
    private final AppenderBase<ILoggingEvent> capture = new AppenderBase<>() {
        @Override
        protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            events.add(event);
        }
    };
    private Level previous;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void everythingWorksAndIsCaptured() {
        OrderFixtures.deleteAll(jdbc);
        CART.replyWith(StubServer.json(200, VALID_CART));
        CUSTOMER.replyWith(StubServer.json(200, ADDRESS));
        INVENTORY.replyWith(StubServer.json(200, reservation("HELD")));
        PAYMENT.replyWith(StubServer.json(200, payment("AUTHORIZED")));

        previous = web.getLevel();
        capture.setContext(root.getLoggerContext());
        capture.start();
        root.addAppender(capture);
        // Where Spring prints whole responses through their toString. At DEBUG it cuts them
        // at 100 characters, which happens to hide the address.
        web.setLevel(Level.TRACE);
    }

    @AfterEach
    void restoreLogging() {
        web.setLevel(previous);
        root.detachAppender(capture);
        OrderFixtures.deleteAll(jdbc);
    }

    @Test
    void aCartThatWasNotEmptiedIsAWarningThatNamesTheOrder() throws Exception {
        CART.replyWith(exchange -> (exchange.getRequestMethod().equals("DELETE")
                ? StubServer.drop() : StubServer.json(200, VALID_CART)).to(exchange));

        checkout().andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        String orderId = jdbc.queryForObject("SELECT public_id FROM orders", String.class);
        assertThat(from("CheckoutService")).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains(orderId, "cart was not emptied");
        });
    }

    /** A shortage is expected traffic, so INFO. The customer is not told what inventory said. */
    @Test
    void inventorysReasonIsLoggedAtInfo() throws Exception {
        INVENTORY.replyWith(StubServer.error(409, "Insufficient stock for SKU-1: available 1"));

        checkout().andExpect(status().isAccepted())
                .andExpect(jsonPath("$.reason").value("Not enough stock for Headphones"));

        assertThat(from("OrderPlacement")).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getFormattedMessage())
                    .contains("Insufficient stock for SKU-1: available 1");
        });
    }

    @Test
    void noAddressEmailOrTokenIsLogged() throws Exception {
        checkout().andExpect(status().isAccepted());
        PAYMENT.replyWith(StubServer.error(402, "Payment declined: Insufficient funds"));
        checkout().andExpect(status().isAccepted());
        PAYMENT.replyWith(StubServer.error(504, "Gateway did not answer"));
        checkout().andExpect(status().isServiceUnavailable());

        // Without this, the test would pass if the responses had never been printed.
        assertThat(lines()).anyMatch(line -> line.contains("shippingAddress=Address[redacted]"));
        assertThat(lines()).noneMatch(line -> line.contains("Lovelace")
                || line.contains("Analytical Way")
                || line.contains("N1 1AA")
                || line.contains(EMAIL)
                || line.contains(CUSTOMER_TOKEN)
                || line.contains(SERVICE_TOKEN));
    }

    private ResultActions checkout() throws Exception {
        return mockMvc.perform(post("/api/orders")
                .with(jwt().jwt(token -> token.tokenValue(CUSTOMER_TOKEN).subject("customer-1")
                                .claim("email", EMAIL))
                        .authorities(new SimpleGrantedAuthority("ROLE_CUSTOMER")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"addressId\":\"" + ADDRESS_ID + "\"}"));
    }

    private List<ILoggingEvent> from(String simpleName) {
        return events.stream()
                .filter(event -> event.getLoggerName().endsWith("." + simpleName))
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
