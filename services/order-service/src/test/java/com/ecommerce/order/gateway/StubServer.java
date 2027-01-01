package com.ecommerce.order.gateway;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

/**
 * A neighbouring service that answers as told and remembers what it was asked.
 *
 * <p>A real server on a real socket, because what is being tested happens there: timeouts,
 * dropped connections, and how many times a request actually arrives.
 */
class StubServer {

    /** What arrived. The request is recorded before the reply, so a dropped one counts. */
    record Received(String method, String path, Headers headers, String body) {

        String header(String name) {
            return headers.getFirst(name);
        }
    }

    interface Reply {
        void to(HttpExchange exchange) throws IOException, InterruptedException;
    }

    private final HttpServer server;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private volatile Reply reply;
    private volatile CountDownLatch hanging = new CountDownLatch(1);

    StubServer() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // Daemon threads: one left hanging must not keep the test JVM alive.
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "stub");
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/", this::handle);
        server.start();
    }

    private void handle(HttpExchange exchange) throws IOException {
        received.add(new Received(
                exchange.getRequestMethod(),
                exchange.getRequestURI().toString(),
                exchange.getRequestHeaders(),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        try (exchange) {
            reply.to(exchange);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    String url() {
        return "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort();
    }

    List<Received> received() {
        return received;
    }

    /** The only request, or a failure saying how many there were. */
    Received onlyRequest() {
        if (received.size() != 1) {
            throw new AssertionError("Expected exactly one request but got " + received);
        }
        return received.getFirst();
    }

    void reset(Reply next) {
        hanging.countDown();
        hanging = new CountDownLatch(1);
        received.clear();
        reply = next;
    }

    void replyWith(Reply next) {
        reply = next;
    }

    static Reply json(int status, String body) {
        return exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
        };
    }

    /** The ApiError every service returns, as common-web writes it. */
    static Reply error(int status, String message) {
        return json(status, """
                {"timestamp":"2026-09-19T12:00:00Z","status":%d,"error":"Error","message":"%s",\
                "path":"/somewhere","correlationId":"c-1","violations":[]}""".formatted(status, message));
    }

    /** Closes the connection without a word, after reading the request. */
    static Reply drop() {
        return HttpExchange::close;
    }

    /** Redirects to the same place, so a client that follows comes straight back. */
    static Reply redirectToSelf() {
        return exchange -> {
            exchange.getResponseHeaders().set("Location", exchange.getRequestURI().toString());
            exchange.sendResponseHeaders(307, -1);
        };
    }

    /** Never answers, until the next reset. */
    Reply hang() {
        CountDownLatch released = hanging;
        return exchange -> released.await();
    }

    /** Sends the status and the start of a body, then nothing more until the next reset. */
    Reply stallAfter(int status) {
        CountDownLatch released = hanging;
        return exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, 1000);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            released.await();
        };
    }
}
