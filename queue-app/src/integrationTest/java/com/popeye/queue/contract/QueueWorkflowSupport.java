package com.popeye.queue.contract;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.popeye.backend.PopeyeBackendApplication;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

/** Real queue HTTP -> real core HTTP/MySQL; there is no fake core business endpoint. */
abstract class QueueWorkflowSupport extends QueueContractSupport {
    static class Servers { static final QueueTestInfrastructure INSTANCE = QueueTestInfrastructure.start(); }
    static ConfigurableApplicationContext core;
    long owner;
    long member;
    long other;
    long popup;
    long slot;
    static QueueTestInfrastructure servers() { return Servers.INSTANCE; }

    @DynamicPropertySource static void services(DynamicPropertyRegistry properties) {
        var servers = servers();
        properties.add("spring.data.redis.host", () -> "127.0.0.1");
        properties.add("spring.data.redis.port", () -> servers.redisPort);
        // Both apps put application.yaml on this classpath; pin the queue app's production timeout.
        properties.add("spring.data.redis.timeout", () -> "1s");
        properties.add("popeye.queue.core-base-url", () -> "http://127.0.0.1:" + servers.corePort);
        properties.add("popeye.queue.internal-secret", () -> "queue-contract-test-only");
        properties.add("popeye.queue.popup-capacity", () -> 2);
        properties.add("popeye.queue.call-batch-size", () -> 2);
        properties.add("popeye.queue.worker.enabled", () -> false);
        properties.add("popeye.queue.worker.interval", () -> "1s");
        properties.add("popeye.queue.call-grace", () -> "180s");
        properties.add("popeye.queue.auto-start-delay", () -> "60s");
        properties.add("popeye.queue.booking-duration", () -> "300s");
        properties.add("popeye.queue.history-retention-after-close", () -> "24h");
    }
    @BeforeEach void fixtures() throws Exception {
        CLOCK.set(NOW);
        ensureCore();
        // Unique MySQL IDs and a dedicated Redis database isolate scenarios. Queue workers are disabled.
        servers().redis("FLUSHDB");
        // Recovery control is durable; explicitly initialise a new test scenario via the production control seam
        // when implemented. No fake recovery implementation is registered.
        if (context.containsBean("queueRecoveryControl")) resume();
        owner = user(); member = user(); other = user();
        popup = popup(NOW.minusSeconds(1), NOW.plusSeconds(3 * 86400), "ENABLED", 0);
        slot = scalar("SELECT id FROM popup_slots WHERE popup_id=?", popup);
    }
    static synchronized void ensureCore() {
        if (core != null) return;
        var servers = servers();
        core = new SpringApplicationBuilder(PopeyeBackendApplication.class)
                .initializers(application -> application.addBeanFactoryPostProcessor(factory ->
                        factory.registerSingleton("applicationClock", CLOCK)))
                .run("--server.port=" + servers.corePort, "--spring.application.name=queue-contract-core",
                        "--spring.datasource.url=" + servers.jdbcUrl(), "--spring.datasource.username=root",
                        "--spring.datasource.password=queue-test-only",
                        "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=" + servers.redisPort,
                        "--management.health.redis.enabled=false",
                        "--popeye.auth.private-key-path=" + KEY_DIRECTORY.resolve("private.pem"),
                        "--popeye.auth.public-key-path=" + KEY_DIRECTORY.resolve("public.pem"),
                        "--popeye.auth.access-token-ttl=3600s", "--popeye.auth.max-concurrent-logins=2",
                        "--popeye.queue.internal-secret=queue-contract-test-only",
                        "--popeye.queue.base-url=http://127.0.0.1:" + servers.queuePort);
        var startedCore = core;
        Runtime.getRuntime().addShutdownHook(new Thread(startedCore::close));
    }
    static synchronized void stopCore() {
        if (core == null) return;
        core.close();
        core = null;
    }
    long user() throws Exception {
        // Match the production login's accepted raw $2b$10$ format.
        String hash = new BCryptPasswordEncoder(BCryptPasswordEncoder.BCryptVersion.$2B, 10).encode("QueuePass123!");
        return insert("INSERT INTO users(email,password_hash,name,birth_date,gender,phone) VALUES (?,?,'Queue Member','2000-01-01','UNDISCLOSED','01000000000')",
                "queue-76-" + UUID.randomUUID() + "@example.test", hash);
    }
    long popup(Instant opens, Instant ends, String visibility, int booked) throws Exception {
        long id = insert("INSERT INTO popups(owner_id,name,location,description,operation_start_date,operation_ends_at,booking_opens_at,max_companions,visibility) VALUES (?,'Queue Popup','Seoul','Queue fixture','2030-06-01',?,?,1,?)",
                owner, Timestamp.from(ends), Timestamp.from(opens), visibility);
        insert("INSERT INTO popup_slots(popup_id,starts_at,ends_at,capacity,booked_count) VALUES (?,?,?,2,?)",
                id, Timestamp.from(NOW.plusSeconds(86400)), Timestamp.from(NOW.plusSeconds(90000)), booked);
        return id;
    }
    long reserve(long user, long popup, String ticket) throws Exception {
        long slot = scalar("SELECT id FROM popup_slots WHERE popup_id=?", popup);
        return insert("INSERT INTO reservations(reservation_number,popup_id,slot_id,user_id,queue_ticket_id,idempotency_key) VALUES (?,?,?,?,?,?)",
                "R" + UUID.randomUUID().toString().replace("-", "").substring(0, 25), popup, slot, user, ticket, UUID.randomUUID().toString());
    }
    long insert(String sql, Object... values) throws Exception {
        try (var connection = servers().connection(); var statement = connection.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            for (int index = 0; index < values.length; index++) statement.setObject(index + 1, values[index]);
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) { assertTrue(keys.next()); return keys.getLong(1); }
        }
    }
    long scalar(String sql, Object... values) throws Exception {
        try (var connection = servers().connection(); var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) statement.setObject(index + 1, values[index]);
            try (var result = statement.executeQuery()) { assertTrue(result.next()); return result.getLong(1); }
        }
    }
    JsonNode issued(long user, long popup) throws Exception {
        var actions = issue(user, popup);
        var result = actions.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated()).andReturn();
        var json = JSON.readTree(result.getResponse().getContentAsString());
        assertTrue(List.of("QUEUE_WAITING", "QUEUE_READY").contains(json.path("code").asString()));
        // Newly issued tickets need not be called synchronously.
        var data = success(actions, 201, json.path("code").asString());
        stateShape(data, popup); return data;
    }
    String ticket(long user) throws Exception { return issued(user, popup).path("ticket").path("ticketId").asString(); }
    JsonNode granted(long user, long popup, String ticket) throws Exception {
        var entry = success(enter(user, popup, ticket), 200, "ENTRY_GRANTED"); entryShape(entry, popup, ticket); return entry;
    }
    JsonNode ready(long user) throws Exception {
        String ticket = ticket(user); tick(); return granted(user, popup, ticket);
    }
    JsonNode state(long user, long popup, String code) throws Exception {
        var data = success(me(user, popup), 200, code); stateShape(data, popup); return data;
    }
    void resume() throws Exception {
        awaitQueueRedis();
        invoke("queueRecoveryControl", "resumeAfterReconciliation");
    }

    private void awaitQueueRedis() throws InterruptedException {
        // The fixture's fresh socket can return PONG before the queue app's shared Lettuce connection recovers.
        var connectionFactory = context.getBean(StringRedisTemplate.class).getConnectionFactory();
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        DataAccessException lastFailure = null;
        do {
            try (var connection = connectionFactory.getConnection()) {
                if ("PONG".equals(connection.ping())) return;
            } catch (DataAccessException failure) {
                lastFailure = failure;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Queue app Redis connection did not become ready before resume", lastFailure);
    }
    Object invoke(String beanName, String methodName, Object... arguments) throws Exception {
        assertTrue(context.containsBean(beanName), "Missing production lifecycle seam: " + beanName);
        var bean = context.getBean(beanName);
        var candidates = java.util.Arrays.stream(bean.getClass().getMethods())
                .filter(method -> method.getName().equals(methodName) && method.getParameterCount() == arguments.length).toList();
        assertEquals(1, candidates.size(), "Define one documented lifecycle entry point: " + methodName);
        try { return candidates.getFirst().invoke(bean, arguments); }
        catch (java.lang.reflect.InvocationTargetException exception) { throw new AssertionError(exception.getCause()); }
    }
    static <T> List<T> concurrently(int count, Callable<T> operation) throws Exception {
        var gate = new CyclicBarrier(count);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = java.util.stream.IntStream.range(0, count).mapToObj(index -> executor.submit(() -> {
                gate.await(10, TimeUnit.SECONDS); return operation.call();
            })).toList();
            var results = new java.util.ArrayList<T>();
            for (var future : futures) results.add(future.get(30, TimeUnit.SECONDS));
            return results;
        }
    }
    java.net.http.HttpResponse<String> core(String method, String path, long user, Map<String, String> headers, String body) throws Exception {
        var builder = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + servers().corePort + path))
                .timeout(java.time.Duration.ofSeconds(5));
        if (user > 0) builder.header("Authorization", "Bearer " + token(user));
        headers.forEach(builder::header);
        builder.method(method, body == null ? java.net.http.HttpRequest.BodyPublishers.noBody() : java.net.http.HttpRequest.BodyPublishers.ofString(body));
        return java.net.http.HttpClient.newHttpClient().send(builder.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
    }
}
