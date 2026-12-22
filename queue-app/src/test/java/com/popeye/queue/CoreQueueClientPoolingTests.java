package com.popeye.queue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import com.popeye.auth.InternalServiceSecurity;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.junit.jupiter.api.Assertions.*;

/** REQ-QUEUE-PERF-002 / #88. Real loopback HTTP and the production client; no mock transport or JVM retry/cache overrides. */
@Timeout(30)
class CoreQueueClientPoolingTests {
    private static final String SECRET = "pooling-test-only";

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(QueueSettings.class)
    @Import(CoreQueueClient.class)
    static class ClientConfiguration {}

    @Test void independentWorkerStartsWithoutAnHttpOrigin() {
        new ApplicationContextRunner().withUserConfiguration(ClientConfiguration.class)
                .withPropertyValues("popeye.queue.independent=true", "popeye.queue.worker.enabled=true",
                        "popeye.queue.worker.interval=1s", "popeye.queue.global-capacity=10",
                        "popeye.queue.popup-capacity=5", "popeye.queue.call-batch-size=2")
                .run(context -> assertNull(context.getStartupFailure()));
    }

    @Test void twoWavesOfTwentyConcurrentRequestsReuseAllConnections() throws Exception {
        // Given: each wave must have twenty in-flight requests before any response is released.
        var arrived = new CountDownLatch[] {new CountDownLatch(20), new CountDownLatch(20)};
        var sequence = new AtomicInteger();
        try (var server = new CoreServer((exchange, request) -> {
            int wave = sequence.getAndIncrement() / 20;
            if (wave >= arrived.length) throw new IllegalStateException("Unexpected request replay");
            arrived[wave].countDown();
            if (!arrived[wave].await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Concurrent wave did not arrive");
            reply(exchange);
        })) {
            clientContext(server, 20).run(context -> {
                assertNull(context.getStartupFailure());
                var client = context.getBean(CoreQueueClient.class);
                // When
                wave(client);
                Set<Integer> firstPorts = ports(server.requests);
                assertEquals(20, firstPorts.size(), "Fixture must establish twenty simultaneous connections");
                wave(client);
                // Then: no idle-cache JVM option may be needed to retain the twenty connections.
                assertEquals(40, server.requests.size());
                Set<Integer> secondPorts = ports(server.requests.subList(20, 40));
                assertEquals(firstPorts, secondPorts, "Second wave opened new connections; http.maxConnections="
                        + System.getProperty("http.maxConnections", "<unset>"));
                assertEquals(20, ports(server.requests).size());
            });
        }
    }

    @Test void fullyReceivedPostIsNeverRetransmittedWhenServerClosesWithoutResponse() throws Exception {
        // Given: warm a reusable connection, then read the entire recover POST and drop its response.
        try (var server = new CoreServer((exchange, request) -> {
            if (request.method().equals("POST")) exchange.close();
            else reply(exchange);
        })) {
            clientContext(server, 20).run(context -> {
                assertNull(context.getStartupFailure());
                var client = context.getBean(CoreQueueClient.class);
                assertTrue(client.control().path("ok").asBoolean());
                // When
                var failure = assertThrows(QueueFailure.class,
                        () -> client.post("recover", Map.of("generation", "test-generation")));
                // Then: count requests on the server, rather than assuming JDK behavior.
                busy(failure);
                var posts = server.requests.stream().filter(request -> request.method().equals("POST")).toList();
                assertEquals(1, posts.size(), "A fully received recover POST must not be replayed");
                assertEquals("/internal/queue/recover", posts.getFirst().path());
                assertEquals("{\"generation\":\"test-generation\"}", posts.getFirst().body());
            });
        }
    }

    @Test void exhaustedRouteReturnsServiceBusyAfterOneSecondWithoutSendingAnotherRequest() throws Exception {
        // Given: the first call holds the only route connection; the server can still accept a second connection.
        var firstArrived = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var arrivals = new AtomicInteger();
        try (var server = new CoreServer((exchange, request) -> {
            if (arrivals.incrementAndGet() == 1) {
                firstArrived.countDown();
                if (!releaseFirst.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("First call was not released");
            }
            reply(exchange);
        })) {
            clientContext(server, 1).run(context -> {
                assertNull(context.getStartupFailure());
                var client = context.getBean(CoreQueueClient.class);
                try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
                    var first = callers.submit(client::control);
                    try {
                        assertTrue(firstArrived.await(5, TimeUnit.SECONDS), "First HTTP call must actually reach core");
                        // When
                        long started = System.nanoTime();
                        var second = callers.submit(client::control);
                        var thrown = assertThrows(ExecutionException.class, () -> second.get(5, TimeUnit.SECONDS));
                        // Then: distinguish pool acquisition from the three-second response timeout.
                        busy(assertInstanceOf(QueueFailure.class, thrown.getCause()));
                        long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();
                        assertTrue(millis >= 700 && millis < 2500, "One-second pool acquisition timeout, elapsed=" + millis + "ms");
                        assertEquals(1, server.requests.size(), "A waiting pool request must not reach core");
                    } finally { releaseFirst.countDown(); }
                    assertTrue(first.get(5, TimeUnit.SECONDS).path("ok").asBoolean());
                }
            });
        } finally { releaseFirst.countDown(); }
    }

    @Test void responseTimeoutRemainsThreeSeconds() throws Exception {
        // Given: core accepts the request but sends no response until the test releases it.
        var release = new CountDownLatch(1);
        try (var server = new CoreServer((exchange, request) -> {
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Slow response was not released");
            reply(exchange);
        })) {
            clientContext(server, 20).run(context -> {
                assertNull(context.getStartupFailure());
                var client = context.getBean(CoreQueueClient.class);
                try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
                    try {
                        // When
                        long started = System.nanoTime();
                        var response = callers.submit(client::control);
                        var thrown = assertThrows(ExecutionException.class, () -> response.get(5, TimeUnit.SECONDS));
                        // Then
                        busy(assertInstanceOf(QueueFailure.class, thrown.getCause()));
                        long millis = Duration.ofNanos(System.nanoTime() - started).toMillis();
                        assertTrue(millis >= 2500 && millis < 5000, "Three-second response timeout, elapsed=" + millis + "ms");
                        assertEquals(1, server.requests.size());
                    } finally { release.countDown(); }
                }
            });
        } finally { release.countDown(); }
    }

    @Test void allInternalGetAndPostRequestsKeepTheirServiceSecretHeader() throws Exception {
        // Given
        try (var server = new CoreServer((exchange, request) -> reply(exchange))) {
            clientContext(server, 20).run(context -> {
                assertNull(context.getStartupFailure());
                var client = context.getBean(CoreQueueClient.class);
                // When: both context variants, control, and all internal POST operations.
                client.context(42, 73); client.context(73); client.control();
                for (String operation : List.of("claims", "committed", "recover", "activate", "reconcile")) {
                    client.post(operation, Map.of("fixture", "body"));
                }
                client.pause("test-generation");
                // Then
                assertEquals(9, server.requests.size());
                assertTrue(server.requests.stream().allMatch(request -> SECRET.equals(request.secret())));
                assertEquals(3, server.requests.stream().filter(request -> request.method().equals("GET")).count());
                assertEquals(6, server.requests.stream().filter(request -> request.method().equals("POST")).count());
            });
        }
    }

    private static ApplicationContextRunner clientContext(CoreServer server, int maxPerRoute) {
        return new ApplicationContextRunner().withUserConfiguration(ClientConfiguration.class).withPropertyValues(
                "popeye.queue.core-base-url=http://127.0.0.1:" + server.server.getAddress().getPort(),
                "popeye.queue.internal-secret=" + SECRET,
                "popeye.queue.core-client.max-connections-per-route=" + maxPerRoute,
                "popeye.queue.core-client.connection-request-timeout=1s",
                "popeye.queue.core-client.connect-timeout=2s",
                "popeye.queue.core-client.response-timeout=3s");
    }

    private static void wave(CoreQueueClient client) throws Exception {
        try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<java.util.concurrent.Future<tools.jackson.databind.JsonNode>>();
            for (int index = 0; index < 20; index++) futures.add(callers.submit(client::control));
            for (var future : futures) assertTrue(future.get(8, TimeUnit.SECONDS).path("ok").asBoolean());
        }
    }

    private static Set<Integer> ports(List<Request> requests) {
        return requests.stream().map(Request::remotePort).collect(Collectors.toSet());
    }

    private static void busy(QueueFailure failure) {
        assertEquals(503, failure.status); assertEquals("SERVICE_BUSY", failure.code);
    }

    private static void reply(HttpExchange exchange) throws IOException {
        byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (var output = exchange.getResponseBody()) { output.write(body); }
    }

    private record Request(String method, String path, int remotePort, String secret, String body) {}
    @FunctionalInterface private interface Scenario { void handle(HttpExchange exchange, Request request) throws Exception; }

    private static final class CoreServer implements AutoCloseable {
        final HttpServer server;
        final List<Request> requests = new CopyOnWriteArrayList<>();
        final List<Exception> fixtureFailures = new CopyOnWriteArrayList<>();
        final java.util.concurrent.ExecutorService handlers = Executors.newVirtualThreadPerTaskExecutor();

        CoreServer(Scenario scenario) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(handlers);
            server.createContext("/internal/queue/", exchange -> {
                var request = new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRemoteAddress().getPort(), exchange.getRequestHeaders().getFirst(InternalServiceSecurity.HEADER),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                requests.add(request);
                try { scenario.handle(exchange, request); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); exchange.close(); }
                catch (IOException disconnected) { exchange.close(); } // Expected after timeout/drop scenarios.
                catch (Exception failure) { fixtureFailures.add(failure); exchange.close(); }
            });
            server.start();
        }

        @Override public void close() {
            server.stop(0); handlers.shutdownNow();
            assertTrue(fixtureFailures.isEmpty(), "HTTP fixture failed, not a client contract Red: " + fixtureFailures);
        }
    }
}
