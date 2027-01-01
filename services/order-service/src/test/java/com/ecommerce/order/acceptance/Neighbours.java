package com.ecommerce.order.acceptance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

/**
 * Keycloak and the four services checkout calls, on real sockets, with <strong>one call log
 * for all of them</strong>, so a test can assert the order of calls to different services.
 *
 * <p>Left alone, each answers as the real service does on success, and refuses a wrong token
 * with a 401 and a request it would not accept with a 400. A test overrides single calls with
 * {@link #answer}. The bodies are written from the real DTOs, named beside each one, and not
 * from what order-service expects.
 */
final class Neighbours {

    static final String SERVICE_TOKEN = "service-token-91bc";
    static final String CUSTOMER_TOKEN_PREFIX = "customer-token-";

    /** Every request checkout may send. {@code OTHER} is one that none of them should get. */
    enum Operation {
        VALIDATE_CART, CLEAR_CART, FIND_ADDRESS, RESERVE, COMMIT, RELEASE, AUTHORIZE, CAPTURE, VOID,
        OTHER
    }

    /** Logged on arrival, before any reply, so an unanswered request counts too. */
    record Call(Operation operation, String method, String path, String token, String correlationId,
                String body) {

        JsonNode json() {
            return parse(body);
        }

        /** The id in {@code /api/reservations/{id}/commit} and the like. */
        String idInPath() {
            return path.split("/")[3];
        }
    }

    record CartLine(String productId, String sku, String name, String unitPrice, int quantity) {
    }

    interface Reply {
        void to(HttpExchange exchange) throws IOException, InterruptedException;
    }

    private record Nth(Operation operation, int occurrence) {
    }

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private final Object lock = new Object();
    private final List<Call> calls = new ArrayList<>();
    private final Map<Nth, Reply> answers = new ConcurrentHashMap<>();
    private final Map<Operation, Runnable> observers = new ConcurrentHashMap<>();
    /** Reservation id to the request that made it. */
    private final Map<String, JsonNode> reservations = new ConcurrentHashMap<>();
    private final Map<String, JsonNode> payments = new ConcurrentHashMap<>();

    private volatile CountDownLatch hanging = new CountDownLatch(1);
    private volatile String validation;
    private volatile String addressId;
    private volatile String address;

    private final String keycloak = serve(this::keycloak);
    private final String cart = serve(exchange -> handle(exchange, CUSTOMER_TOKEN_PREFIX));
    private final String customer = serve(exchange -> handle(exchange, CUSTOMER_TOKEN_PREFIX));
    private final String inventory = serve(exchange -> handle(exchange, SERVICE_TOKEN));
    private final String payment = serve(exchange -> handle(exchange, SERVICE_TOKEN));

    String tokenUri() {
        return keycloak + "/token";
    }

    String cartUrl() {
        return cart;
    }

    String customerUrl() {
        return customer;
    }

    String inventoryUrl() {
        return inventory;
    }

    String paymentUrl() {
        return payment;
    }

    // ---------------------------------------------------------- what tests say

    void reset() {
        hanging.countDown();
        hanging = new CountDownLatch(1);
        answers.clear();
        observers.clear();
        reservations.clear();
        payments.clear();
        forgetCalls();
    }

    void forgetCalls() {
        synchronized (lock) {
            calls.clear();
        }
    }

    /** A cart that passes validation. */
    void cartHolds(CartLine... lines) {
        validation = validation(List.of(), lines);
    }

    /** A cart that does not. */
    void cartIsInvalid(List<Map<String, Object>> issues, CartLine... lines) {
        validation = validation(issues, lines);
    }

    /** Any other address id is a 404, as for an address that belongs to someone else. */
    void addressExists(UUID id, String body) {
        addressId = id.toString();
        address = body;
    }

    /** Replaces the answer to the nth such call, counted from 1. */
    void answer(Operation operation, int occurrence, Reply reply) {
        answers.put(new Nth(operation, occurrence), reply);
    }

    /** Runs on the stub's own thread when the call arrives, before it is answered. */
    void whenReceived(Operation operation, Runnable observer) {
        observers.put(operation, observer);
    }

    // -------------------------------------------------------- what tests read

    List<Call> calls() {
        synchronized (lock) {
            return List.copyOf(calls);
        }
    }

    List<Call> calls(Operation operation) {
        return calls().stream().filter(call -> call.operation() == operation).toList();
    }

    List<Operation> operations() {
        return calls().stream().map(Call::operation).toList();
    }

    /** The reservation made for a product, which is how a test tells two lines apart. */
    String reservationFor(String sku) {
        return reservations.entrySet().stream()
                .filter(entry -> entry.getValue().path("sku").asText().equals(sku))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Nothing was reserved for " + sku));
    }

    /** Returns as soon as another call arrives, or after {@code patience} if none does. */
    void waitForAnotherCall(Duration patience) throws InterruptedException {
        long deadline = System.nanoTime() + patience.toNanos();
        synchronized (lock) {
            int before = calls.size();
            long left = patience.toMillis();
            while (calls.size() == before && left > 0) {
                lock.wait(left);
                left = (deadline - System.nanoTime()) / 1_000_000;
            }
        }
    }

    // ---------------------------------------------------------------- replies

    static Reply json(int status, String body) {
        return exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
        };
    }

    /** common-web's {@code ApiError}, which every service returns. */
    static Reply error(int status, String error, String message) {
        return json(status, errorBody(status, error, message));
    }

    /** Closes the connection after reading the request. */
    static Reply drop() {
        return HttpExchange::close;
    }

    /** Never answers, until the next reset. */
    Reply hang() {
        CountDownLatch released = hanging;
        return exchange -> released.await();
    }

    // ------------------------------------------------------------ the servers

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException, InterruptedException;
    }

    private static String serve(Handler handler) {
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // Daemon threads: one left hanging must not keep the test JVM alive.
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "neighbour");
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/", exchange -> {
            try (exchange) {
                handler.handle(exchange);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        return "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort();
    }

    /** Not logged: when the token is fetched is the gateway package's business. */
    private void keycloak(HttpExchange exchange) throws IOException, InterruptedException {
        exchange.getRequestBody().readAllBytes();
        json(200, """
                {"access_token":"%s","expires_in":900,"refresh_expires_in":0,"token_type":"Bearer",
                 "not-before-policy":0,"scope":"profile email"}""".formatted(SERVICE_TOKEN)).to(exchange);
    }

    private void handle(HttpExchange exchange, String expectedToken)
            throws IOException, InterruptedException {
        String path = exchange.getRequestURI().toString();
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        String token = authorization == null ? "" : authorization.replaceFirst("^Bearer ", "");
        Call call = new Call(
                operation(exchange.getRequestMethod(), path), exchange.getRequestMethod(), path, token,
                exchange.getRequestHeaders().getFirst("X-Correlation-Id"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

        int occurrence;
        synchronized (lock) {
            calls.add(call);
            occurrence = (int) calls.stream().filter(c -> c.operation() == call.operation()).count();
            lock.notifyAll();
        }
        Runnable observer = observers.get(call.operation());
        if (observer != null) {
            observer.run();
        }

        Reply chosen = answers.get(new Nth(call.operation(), occurrence));
        if (chosen == null) {
            // Spring Security's 401 has no body.
            chosen = token.startsWith(expectedToken) ? usualAnswer(call) : json(401, "");
        }
        chosen.to(exchange);
    }

    private static Operation operation(String method, String path) {
        String request = method + " " + path;
        if (request.equals("POST /api/cart/validate")) {
            return Operation.VALIDATE_CART;
        } else if (request.equals("DELETE /api/cart")) {
            return Operation.CLEAR_CART;
        } else if (request.matches("GET /api/customers/me/addresses/[^/]+")) {
            return Operation.FIND_ADDRESS;
        } else if (request.equals("POST /api/reservations")) {
            return Operation.RESERVE;
        } else if (request.matches("POST /api/reservations/[^/]+/commit")) {
            return Operation.COMMIT;
        } else if (request.matches("DELETE /api/reservations/[^/]+")) {
            return Operation.RELEASE;
        } else if (request.equals("POST /api/payments/authorize")) {
            return Operation.AUTHORIZE;
        } else if (request.matches("POST /api/payments/[^/]+/capture")) {
            return Operation.CAPTURE;
        } else if (request.matches("POST /api/payments/[^/]+/void")) {
            return Operation.VOID;
        }
        return Operation.OTHER;
    }

    private Reply usualAnswer(Call call) {
        return switch (call.operation()) {
            case VALIDATE_CART -> json(200, validation);
            case CLEAR_CART -> json(200, cart());
            case FIND_ADDRESS -> call.path().endsWith("/" + addressId)
                    ? json(200, address)
                    // AddressService.require, through common-web's ResourceNotFoundException.
                    : error(404, "Not Found", "Address not found");
            case RESERVE -> reserve(call.json());
            case COMMIT -> settle(call, "COMMITTED");
            case RELEASE -> settle(call, "RELEASED");
            case AUTHORIZE -> authorize(call.json());
            case CAPTURE -> payment(call, "CAPTURED");
            case VOID -> payment(call, "VOIDED");
            case OTHER -> error(404, "Not Found", "No such endpoint");
        };
    }

    // ------------------------------------------------------------------- cart

    /** cart-service: api/dto/CartValidationResponse. */
    private static String validation(List<Map<String, Object>> issues, CartLine... lines) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("valid", issues.isEmpty());
        body.put("issues", issues);
        body.put("cart", parse(cart(lines)));
        return write(body);
    }

    /** cart-service: CartValidationResponse.Issue.priceChanged. */
    static Map<String, Object> priceChanged(CartLine line, String from, String to) {
        return issue(line, "PRICE_CHANGED", new BigDecimal(from), new BigDecimal(to));
    }

    /** cart-service: CartValidationResponse.Issue.unavailable, which has no prices. */
    static Map<String, Object> unavailable(CartLine line) {
        return issue(line, "UNAVAILABLE", null, null);
    }

    private static Map<String, Object> issue(CartLine line, String type, BigDecimal from, BigDecimal to) {
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("productId", line.productId());
        issue.put("productName", line.name());
        issue.put("type", type);
        issue.put("oldPrice", from);
        issue.put("newPrice", to);
        return issue;
    }

    /** cart-service: api/dto/CartResponse and CartItemResponse. */
    private static String cart(CartLine... lines) {
        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        int count = 0;
        for (CartLine line : lines) {
            BigDecimal price = new BigDecimal(line.unitPrice());
            BigDecimal lineTotal = price.multiply(BigDecimal.valueOf(line.quantity()));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("productId", line.productId());
            item.put("sku", line.sku());
            item.put("productName", line.name());
            item.put("unitPrice", price);
            item.put("quantity", line.quantity());
            item.put("lineTotal", lineTotal);
            item.put("imageUrl", null);
            items.add(item);
            subtotal = subtotal.add(lineTotal);
            count += line.quantity();
        }
        Map<String, Object> cart = new LinkedHashMap<>();
        cart.put("id", "5a1e0c52-0000-4000-8000-000000000001");
        cart.put("currency", "USD");
        cart.put("items", items);
        cart.put("itemCount", count);
        cart.put("subtotal", subtotal);
        cart.put("expiresAt", "2026-10-19T12:00:00Z");
        return write(cart);
    }

    // -------------------------------------------------------------- inventory

    /** inventory-service: limits from ReserveRequest, body from ReservationResponse. */
    private Reply reserve(JsonNode request) {
        int quantity = request.path("quantity").asInt();
        if (request.path("orderId").asText().isBlank() || request.path("sku").asText().isBlank()
                || quantity < 1 || quantity > 999) {
            return error(400, "Bad Request", "Validation failed");
        }
        String id = UUID.randomUUID().toString();
        reservations.put(id, request);
        return json(201, reservation(id, request, "HELD"));
    }

    private Reply settle(Call call, String status) {
        JsonNode request = reservations.get(call.idInPath());
        return request == null
                ? error(404, "Not Found", "Reservation not found: " + call.idInPath())
                : json(200, reservation(call.idInPath(), request, status));
    }

    private static String reservation(String id, JsonNode request, String status) {
        return """
                {"id":"%s","orderId":"%s","sku":"%s","quantity":%d,"status":"%s",
                 "expiresAt":"2026-09-19T12:15:00Z"}""".formatted(id, request.path("orderId").asText(),
                request.path("sku").asText(), request.path("quantity").asInt(), status);
    }

    /** inventory-service: InsufficientStockException, a 409 from its SecurityConfig. */
    static Reply insufficientStock(String sku) {
        return error(409, "Conflict",
                "Insufficient stock for " + sku + ": requested 3, available 1");
    }

    /** inventory-service: StockService.requireHeld, as a ConflictException. */
    static Reply alreadyExpired() {
        return error(409, "Conflict", "Reservation is already EXPIRED");
    }

    // ---------------------------------------------------------------- payment

    /** payment-service: limits from AuthorizeRequest, body from PaymentResponse. */
    private Reply authorize(JsonNode request) {
        BigDecimal amount = request.path("amount").decimalValue();
        if (amount.compareTo(new BigDecimal("0.01")) < 0 || amount.stripTrailingZeros().scale() > 4
                || request.path("orderId").asText().isBlank()
                || request.path("customerId").asText().isBlank()
                || request.path("idempotencyKey").asText().isBlank()
                || !request.path("methodType").asText().equals("CARD")
                || request.path("currency").asText().length() != 3) {
            return error(400, "Bad Request", "Validation failed");
        }
        String id = UUID.randomUUID().toString();
        payments.put(id, request);
        return json(201, paymentBody(id, request, "AUTHORIZED"));
    }

    private Reply payment(Call call, String status) {
        JsonNode request = payments.get(call.idInPath());
        return request == null
                ? error(404, "Not Found", "Payment %s not found".formatted(call.idInPath()))
                : json(200, paymentBody(call.idInPath(), request, status));
    }

    private static String paymentBody(String id, JsonNode request, String status) {
        String amount = request.path("amount").decimalValue().toPlainString();
        return """
                {"id":"%s","orderId":"%s","status":"%s","amount":%s,"currency":"%s",
                 "amountCaptured":%s,"methodType":"CARD","methodBrand":"VISA","methodLast4":"4242",
                 "gatewayReference":"auth_1","declineReason":null,
                 "createdAt":"2026-09-19T12:00:00Z","updatedAt":"2026-09-19T12:00:00Z"}"""
                .formatted(id, request.path("orderId").asText(), status, amount,
                        request.path("currency").asText(), status.equals("CAPTURED") ? amount : "0.0000");
    }

    /** payment-service: PaymentDeclinedException, with SimulatedPaymentGateway's reason. */
    static Reply declined() {
        return error(402, "Payment Required", "Payment declined: Insufficient funds");
    }

    /** payment-service: GatewayUnavailableException, thrown by PaymentController. */
    static Reply gatewayTimeout() {
        return error(504, "Gateway Timeout", "Gateway did not answer for payment 1");
    }

    // ------------------------------------------------------------------- json

    /** Exactly the fields of common-web's {@code ApiError}. */
    private static String errorBody(int status, String error, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", "2026-09-19T12:00:00Z");
        body.put("status", status);
        body.put("error", error);
        body.put("message", message);
        body.put("path", "/somewhere");
        body.put("correlationId", "c-1");
        body.put("violations", List.of());
        return write(body);
    }

    static JsonNode parse(String json) {
        try {
            return JSON.readTree(json);
        } catch (JsonProcessingException e) {
            throw new AssertionError("Not JSON: " + json, e);
        }
    }

    private static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new AssertionError(e);
        }
    }
}
