package com.ecommerce.cart.service;

import com.ecommerce.cart.config.CartProperties;
import com.ecommerce.cart.service.CatalogClient.CatalogProduct;
import com.ecommerce.cart.service.CatalogClient.CatalogUnavailableException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.web.client.RestTemplateBuilder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the client makes of each kind of answer, on a real socket and without Spring.
 *
 * <p>{@code UnavailableProductAcceptanceTest} covers the full table through the endpoints.
 * This class adds what a shopper cannot see from there: a redirect that must not be
 * followed, and a body that stalls after a good status.
 *
 * <p>Verified by breaking {@link CatalogClient}, one change at a time:
 * <ul>
 *   <li>Following redirects again: every {@code aRedirectIsNotFollowed} case returned the
 *       product from the other end, and no acceptance test noticed.</li>
 *   <li>No read timeout: the stalled body hung until JUnit gave up after 10 seconds.</li>
 *   <li>Reading the body of a {@code 404}: it became an outage.</li>
 *   <li>Reading the body of other {@code 4xx} answers, or treating them as a {@code 404}:
 *       the 400 and 410 cases stopped throwing.</li>
 *   <li>Ignoring {@code active}: the discontinued product was returned.</li>
 *   <li>Reading a missing {@code active} as {@code false}: it came back as not for sale.</li>
 * </ul>
 * Removing the {@code id} and {@code price} checks fails only the acceptance tests.
 */
class CatalogClientTest {

    private static final String LAPTOP = "a1b2c3d4-0001-4e5f-8a9b-000000000001";
    private static final String PRODUCT_PATH = "/api/products/" + LAPTOP;
    private static final String MOVED_PATH = "/moved";

    private interface Reply {
        void to(HttpExchange exchange) throws IOException, InterruptedException;
    }

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final CountDownLatch testOver = new CountDownLatch(1);
    private HttpServer server;
    private ExecutorService threads;
    private volatile Reply reply;

    @BeforeEach
    void startCatalog() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // Daemon threads: a stalled reply must not keep the test JVM alive.
        threads = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "stub-catalog");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(threads);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopCatalog() {
        testOver.countDown();
        server.stop(0);
        threads.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requests.add(path);
        try (exchange) {
            (path.equals(MOVED_PATH) ? json(200, product("true")) : reply).to(exchange);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- answers

    @Test
    void anActiveProductIsReturnedWithTheFieldsACartLineCopies() {
        reply = json(200, product("true"));

        CatalogProduct found = client(Duration.ofSeconds(2)).findProduct(LAPTOP).orElseThrow();

        assertThat(found.id()).isEqualTo(LAPTOP);
        assertThat(found.sku()).isEqualTo("LAP-0001");
        assertThat(found.name()).isEqualTo("Meridian 14 Ultrabook");
        assertThat(found.price()).isEqualByComparingTo("1499");
        assertThat(found.imageUrl()).isEqualTo("http://img/laptop");
    }

    @Test
    void aDiscontinuedProductIsNotForSale() {
        reply = json(200, product("false"));

        assertThat(client(Duration.ofSeconds(2)).findProduct(LAPTOP)).isEmpty();
    }

    /** The body is not even JSON: for a 404 the status alone decides. */
    @Test
    void aMissingProductIsNotForSaleWhateverTheBodySays() {
        reply = exchange -> send(exchange, 404, "text/html", "<html>gone</html>");

        assertThat(client(Duration.ofSeconds(2)).findProduct(LAPTOP)).isEmpty();
    }

    // -------------------------------------------------------------- no answer

    /** A complete, active product each time, so only the status can be what is refused. */
    @ParameterizedTest
    @ValueSource(ints = {201, 203, 400, 410, 500})
    void anyOtherStatusIsAnOutageEvenWithACompleteProduct(int status) {
        reply = json(status, product("true"));

        assertNoAnswer(Duration.ofSeconds(2));
    }

    @Test
    void aMissingActiveFlagIsAnOutageNotADiscontinuedProduct() {
        reply = json(200, product("null"));

        assertNoAnswer(Duration.ofSeconds(2));
    }

    /** The other end has a complete, active product: following would look like success. */
    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void aRedirectIsNotFollowed(int status) {
        reply = exchange -> {
            exchange.getResponseHeaders().set("Location", MOVED_PATH);
            exchange.sendResponseHeaders(status, -1);
        };

        assertNoAnswer(Duration.ofSeconds(2));
        assertThat(requests).containsExactly(PRODUCT_PATH);
    }

    /**
     * The status and half a product arrive in time, and the rest never does. A timeout that
     * covered only the headers would leave the shopper's request hanging.
     */
    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aBodyThatStallsPartwayIsAnOutage() {
        reply = exchange -> {
            byte[] body = product("true").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body, 0, body.length / 2);
            exchange.getResponseBody().flush();
            testOver.await();
        };

        assertNoAnswer(Duration.ofMillis(500));
        assertThat(requests).containsExactly(PRODUCT_PATH);
    }

    // ---------------------------------------------------------------- helpers

    private void assertNoAnswer(Duration timeout) {
        CatalogClient client = client(timeout);
        assertThatThrownBy(() -> client.findProduct(LAPTOP))
                .isInstanceOf(CatalogUnavailableException.class);
    }

    private CatalogClient client(Duration timeout) {
        String url = "http://" + server.getAddress().getHostString()
                + ":" + server.getAddress().getPort();
        return new CatalogClient(new RestTemplateBuilder(), new CartProperties(
                Duration.ofHours(1), Duration.ofMinutes(5), url, timeout));
    }

    /** Every field of catalog-service's ProductResponse. */
    private static String product(String active) {
        return """
                {"id":"%s","sku":"LAP-0001","name":"Meridian 14 Ultrabook",
                 "description":"For tests","price":1499.0000,"categoryName":"Laptops",
                 "categorySlug":"laptops","imageUrl":"http://img/laptop","active":%s}"""
                .formatted(LAPTOP, active);
    }

    private static Reply json(int status, String body) {
        return exchange -> send(exchange, status, "application/json", body);
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
