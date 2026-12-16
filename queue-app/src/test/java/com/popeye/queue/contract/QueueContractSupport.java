package com.popeye.queue.contract;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.popeye.backend.member.QueueTestTokens;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Refs #76. Fixtures and assertions only: no queue controller, repository, Lua, or state machine. */
abstract class QueueContractSupport {
    static final Instant NOW = Instant.parse("2030-06-01T00:00:00Z");
    static final JsonMapper JSON = new JsonMapper();
    static final MovingClock CLOCK = new MovingClock();
    static final Path KEY_DIRECTORY = keys();
    static final String EXCLUDE_DB = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration";

    @Autowired MockMvc mvc;
    @Autowired ApplicationContext context;
    @TestBean(name = "applicationClock", methodName = "queueClock", enforceOverride = true)
    Clock applicationClock;
    static Clock queueClock() { return CLOCK; }

    @DynamicPropertySource
    static void authentication(DynamicPropertyRegistry properties) {
        properties.add("popeye.auth.public-key-path", () -> KEY_DIRECTORY.resolve("public.pem").toString());
    }

    static String token(long member) {
        return QueueTestTokens.issue(CLOCK, KEY_DIRECTORY, member);
    }

    ResultActions me(long member, long popup) throws Exception {
        return mvc.perform(get("/api/popups/{id}/me", popup).header("Authorization", "Bearer " + token(member)));
    }
    ResultActions issue(long member, long popup) throws Exception { return issue(member, popup, "{}"); }
    ResultActions issue(long member, long popup, String body) throws Exception {
        return mvc.perform(post("/api/popups/{id}/queue/tickets", popup)
                .header("Authorization", "Bearer " + token(member)).contentType("application/json").content(body));
    }
    ResultActions enter(long member, long popup, String ticket) throws Exception {
        return mvc.perform(post("/api/popups/{id}/entry", popup).header("Authorization", "Bearer " + token(member))
                .contentType("application/json").content(JSON.writeValueAsString(java.util.Map.of("ticketId", ticket))));
    }
    ResultActions start(long member, long popup, String entryToken) throws Exception {
        var request = post("/api/popups/{id}/entry/start", popup).header("Authorization", "Bearer " + token(member));
        if (entryToken != null) request.header("X-Entry-Token", entryToken);
        return mvc.perform(request);
    }
    ResultActions snapshot(long popup) throws Exception { return mvc.perform(get("/api/popups/{id}/queue/status", popup)); }

    static JsonNode success(ResultActions result, int status, String code) throws Exception {
        var response = result.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code))
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(header().doesNotExist("Set-Cookie")).andReturn();
        assertNull(response.getRequest().getSession(false));
        var json = JSON.readTree(response.getResponse().getContentAsString());
        assertEquals(2, json.size());
        assertTrue(json.path("data").isObject());
        responseTimes(json.path("data"));
        if (!code.equals("QUEUE_STATUS")) noStore(response);
        return json.path("data");
    }
    static void error(ResultActions result, int status, String code) throws Exception {
        var response = result.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code))
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(header().doesNotExist("Set-Cookie")).andReturn();
        noStore(response);
        var json = JSON.readTree(response.getResponse().getContentAsString());
        assertEquals(3, json.size());
        assertTrue(json.path("message").isString());
        assertFalse(json.path("message").asString().isBlank());
        assertTrue(json.path("fieldErrors").isArray());
        if (status != 400) assertTrue(json.path("fieldErrors").isEmpty());
        assertNull(response.getRequest().getSession(false));
    }
    static void noStore(MvcResult result) {
        String cache = result.getResponse().getHeader("Cache-Control");
        assertNotNull(cache);
        assertTrue(java.util.Arrays.stream(cache.split(",")).map(String::strip).anyMatch("no-store"::equalsIgnoreCase));
    }
    static void stateShape(JsonNode data, long popup) {
        assertEquals(5, data.size());
        assertEquals(Long.toString(popup), data.path("popupId").asString());
        for (String field : List.of("ticket", "entry", "reservationId", "serverTime")) assertTrue(data.has(field));
        assertEquals(CLOCK.instant().truncatedTo(ChronoUnit.SECONDS), instant(data, "serverTime"));
        if (!data.path("ticket").isNull()) {
            var ticket = data.path("ticket");
            assertEquals(5, ticket.size());
            assertDoesNotThrow(() -> java.util.UUID.fromString(ticket.path("ticketId").asString()));
            assertTrue(ticket.path("number").isIntegralNumber());
            assertTrue(ticket.path("number").asLong() > 0);
            instant(ticket, "issuedAt");
            assertTrue(ticket.has("calledAt"));
            assertTrue(ticket.has("entryDeadlineAt"));
        }
    }
    static Instant instant(JsonNode node, String field) {
        assertTrue(node.path(field).isString(), field + " must be a timestamp");
        assertTrue(node.path(field).asString().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(Z|[+-]\\d{2}:\\d{2})"),
                field + " must have an offset and no fractional seconds: " + node.path(field).asString());
        return java.time.OffsetDateTime.parse(node.path(field).asString()).toInstant();
    }
    private static void responseTimes(JsonNode node) {
        if (node.isObject()) {
            for (String field : List.of("serverTime", "issuedAt", "calledAt", "entryDeadlineAt", "observedAt",
                    "enteredAt", "autoStartsAt", "startedAt", "expiresAt")) {
                if (node.has(field) && !node.path(field).isNull()) {
                    Instant value = instant(node, field);
                    if (field.equals("serverTime")) assertEquals(CLOCK.instant().truncatedTo(ChronoUnit.SECONDS), value);
                }
            }
        }
        if (node.isObject() || node.isArray()) for (JsonNode child : node) responseTimes(child);
    }
    static void entryShape(JsonNode entry, long popup, String ticket) {
        assertEquals(10, entry.size());
        assertEquals(Long.toString(popup), entry.path("popupId").asString());
        assertEquals(ticket, entry.path("ticketId").asString());
        assertDoesNotThrow(() -> java.util.UUID.fromString(entry.path("entryId").asString()));
        assertTrue(entry.path("entryToken").isString());
        assertTrue(entry.path("entryToken").asString().length() >= 43);
        assertEquals(instant(entry, "enteredAt").plusSeconds(60), instant(entry, "autoStartsAt"));
        for (String field : List.of("startedAt", "expiresAt", "remainingSeconds")) assertTrue(entry.has(field));
        instant(entry, "serverTime");
    }

    /** One proposed production seam for deterministic worker execution; never supply a fake worker. */
    void tick() throws Exception {
        assertTrue(context.containsBean("queueAdmissionWorker"),
                "Missing production queueAdmissionWorker.runOnce(): implement queue admission, do not add a test fake");
        var worker = context.getBean("queueAdmissionWorker");
        var method = worker.getClass().getMethod("runOnce");
        try { method.invoke(worker); }
        catch (java.lang.reflect.InvocationTargetException exception) { throw new AssertionError(exception.getCause()); }
    }

    static MockHttpServletRequestBuilder route(String method, String path) {
        return request(org.springframework.http.HttpMethod.valueOf(method), path);
    }

    static final class MovingClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
        void set(Instant value) { now.set(value); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) {
            return new Clock() {
                public ZoneId getZone() { return zone; }
                public Clock withZone(ZoneId other) { return MovingClock.this.withZone(other); }
                public Instant instant() { return MovingClock.this.instant(); }
            };
        }
        @Override public Instant instant() { return now.get(); }
    }
    private static Path keys() {
        try {
            Path directory = Files.createTempDirectory("popeye-queue-76-keys-");
            var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            pem(directory.resolve("private.pem"), "PRIVATE KEY", pair.getPrivate().getEncoded());
            pem(directory.resolve("public.pem"), "PUBLIC KEY", pair.getPublic().getEncoded());
            directory.toFile().deleteOnExit();
            return directory;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }
    private static void pem(Path file, String label, byte[] bytes) throws Exception {
        Files.writeString(file, "-----BEGIN " + label + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(bytes)
                + "\n-----END " + label + "-----\n");
        file.toFile().deleteOnExit();
    }
}
