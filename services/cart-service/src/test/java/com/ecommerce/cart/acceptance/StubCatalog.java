package com.ecommerce.cart.acceptance;

import com.ecommerce.common.web.ApiError;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * catalog-service as cart-service sees it: a real socket answering
 * {@code GET /api/products/{id}}.
 *
 * <p>The bodies come from the other side of the boundary, not from what
 * {@code CatalogClient} hopes to receive:
 * <ul>
 *   <li>products: every field of
 *       {@code services/catalog-service/.../catalog/api/dto/ProductResponse.java}, plus
 *       the {@code active} field the brief adds;</li>
 *   <li>errors: the real {@link ApiError}, as {@code GlobalExceptionHandler} in
 *       common-web builds it.</li>
 * </ul>
 */
class StubCatalog {

    interface Reply {
        void to(HttpExchange exchange) throws IOException, InterruptedException;
    }

    private static final String PRODUCTS = "/api/products/";

    private static final ObjectMapper JSON = JsonMapper.builder()
            .findAndAddModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    private final Map<String, Reply> replies = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final int port;
    private HttpServer server;
    private ExecutorService threads;

    StubCatalog() {
        open(0);
        port = server.getAddress().getPort();
    }

    String url() {
        return "http://" + InetAddress.getLoopbackAddress().getHostAddress() + ":" + port;
    }

    /** Listening again if a test closed it, with nothing on sale and nothing recorded. */
    void reset() {
        if (server == null) {
            open(port);
        }
        replies.clear();
        requests.clear();
    }

    void answer(String productId, Reply reply) {
        replies.put(productId, reply);
    }

    void forgetRequests() {
        requests.clear();
    }

    /** Each request as "METHOD path". */
    List<String> requests() {
        return requests;
    }

    /** Stops listening, so the next connection is refused. */
    void close() {
        server.stop(0);
        threads.shutdownNow();
        server = null;
    }

    private void open(int onPort) {
        try {
            server = HttpServer.create(
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), onPort), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // Daemon threads: a deliberately slow reply must not keep the test JVM alive.
        threads = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "stub-catalog");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(threads);
        server.createContext("/", this::handle);
        server.start();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requests.add(exchange.getRequestMethod() + " " + path);
        Reply reply = path.startsWith(PRODUCTS)
                ? replies.get(path.substring(PRODUCTS.length())) : null;
        try (exchange) {
            // An unplanned request is a test mistake. 418 keeps it from passing for a
            // missing product.
            (reply == null ? error(418, "No reply planned for " + path) : reply).to(exchange);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // --------------------------------------------------------------- replies

    static ObjectNode product(String id, String sku, String name, String price, boolean active) {
        return JSON.createObjectNode()
                .put("id", id)
                .put("sku", sku)
                .put("name", name)
                .put("description", "For tests")
                .put("price", new BigDecimal(price))
                .put("categoryName", "Laptops")
                .put("categorySlug", "laptops")
                .putNull("imageUrl")
                .put("active", active);
    }

    static Reply json(int status, ObjectNode body) {
        return raw(status, "application/json", body.toString());
    }

    static Reply error(int status, String message) {
        return exchange -> raw(status, "application/json", write(ApiError.of(
                status, "Error", message, exchange.getRequestURI().getPath(), "c-1")))
                .to(exchange);
    }

    /** What CatalogService.getProduct throws for an unknown id, once mapped. */
    static Reply notFound(String productId) {
        return exchange -> raw(404, "application/json", write(ApiError.of(
                404, "Not Found", "Product not found: " + productId,
                exchange.getRequestURI().getPath(), "c-1")))
                .to(exchange);
    }

    static Reply raw(int status, String contentType, String body) {
        return exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
        };
    }

    static Reply emptyBody(int status) {
        return exchange -> exchange.sendResponseHeaders(status, -1);
    }

    /** The right answer, too late. */
    static Reply after(long millis, Reply reply) {
        return exchange -> {
            Thread.sleep(millis);
            reply.to(exchange);
        };
    }

    private static String write(ApiError error) {
        try {
            return JSON.writeValueAsString(error);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }
}
