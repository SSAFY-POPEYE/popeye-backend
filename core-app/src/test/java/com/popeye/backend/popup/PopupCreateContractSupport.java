package com.popeye.backend.popup;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.junit.jupiter.api.Assertions.*;

/** API-15 / FN-13, Refs #53, #68. Real routing and JWT authentication are retained. */
abstract class PopupCreateContractSupport {
    static final Instant NOW = Instant.parse("2030-06-01T00:00:00Z");
    static final JsonMapper JSON = new JsonMapper();
    static final String EXCLUDE_DB = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
            + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration";
    private static final KeyPair KEYS = keyPair();
    private static final Path KEY_DIR = keyDirectory();
    private static final Path PRIVATE = pem("private.pem", "PRIVATE KEY", KEYS.getPrivate().getEncoded());
    private static final Path PUBLIC = pem("public.pem", "PUBLIC KEY", KEYS.getPublic().getEncoded());
    static final MovingClock TEST_CLOCK = new MovingClock();

    @Autowired MockMvc mvc;
    @TestBean(name = "applicationClock", methodName = "popupCreateClock", enforceOverride = true)
    Clock applicationClock;
    static Clock popupCreateClock() { return TEST_CLOCK; }

    @BeforeEach
    void resetClock() { TEST_CLOCK.set(NOW); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("popeye.auth.private-key-path", PRIVATE::toString);
        registry.add("popeye.auth.public-key-path", PUBLIC::toString);
        registry.add("popeye.auth.access-token-ttl", () -> "120s");
        registry.add("popeye.auth.max-concurrent-logins", () -> "1");
    }

    static Map<String, Object> validBody() {
        var body = new LinkedHashMap<String, Object>();
        body.put("name", "Summer Popup");
        body.put("location", "Seoul");
        body.put("description", "First line\nSecond line");
        body.put("operationStartDate", "2030-06-03");
        body.put("operationEndDate", "2030-06-04");
        body.put("bookingOpensAt", "2030-06-02T09:00:00+09:00");
        body.put("maxCompanions", 2);
        body.put("timeSlots", new ArrayList<>(List.of(
                slot("2030-06-03T10:00:00+09:00", "2030-06-03T11:00:00+09:00", 50),
                slot("2030-06-04T10:00:00+09:00", "2030-06-04T11:00:00+09:00", 10))));
        return body;
    }

    static Map<String, Object> slot(String start, String end, int capacity) {
        var result = new LinkedHashMap<String, Object>();
        result.put("startsAt", start);
        result.put("endsAt", end);
        result.put("capacity", capacity);
        return result;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> slots(Map<String, Object> body) {
        return (List<Map<String, Object>>) body.get("timeSlots");
    }

    ResultActions create(long memberId, String key, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/host/popups").header("Authorization", "Bearer " + token(memberId))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(body))).andDo(PopupCreateContractSupport::assertCommonResponse);
    }

    static void assertCommonResponse(MvcResult result) throws Exception {
        var response = result.getResponse();
        String cacheControl = response.getHeader("Cache-Control");
        assertNotNull(cacheControl);
        assertTrue(java.util.Arrays.stream(cacheControl.split(",")).map(String::strip)
                .anyMatch("no-store"::equalsIgnoreCase), "Cache-Control must prohibit storage");
        assertNull(response.getHeader("Set-Cookie"));
        assertNull(result.getRequest().getSession(false));
        if (response.getStatus() == 503) return; // Existing empty-body infrastructure failure policy.
        assertNotNull(response.getContentType());
        assertTrue(MediaType.APPLICATION_JSON.isCompatibleWith(MediaType.parseMediaType(response.getContentType())));
        if (response.getStatus() >= 400) {
            var error = JSON.readTree(response.getContentAsString());
            assertEquals(3, error.size(), "Only code, message and fieldErrors belong in an error");
            assertTrue(error.path("code").isString());
            assertFalse(error.path("code").asString().isBlank());
            assertTrue(error.path("message").isString());
            assertFalse(error.path("message").asString().isBlank());
            assertTrue(error.path("fieldErrors").isArray());
            if (response.getStatus() != 400) assertTrue(error.path("fieldErrors").isEmpty());
            for (var field : error.path("fieldErrors")) {
                assertEquals(2, field.size());
                assertTrue(field.path("field").isString());
                assertFalse(field.path("field").asString().isBlank());
                assertTrue(field.path("reason").isString());
                assertFalse(field.path("reason").asString().isBlank());
            }
        }
    }

    static String token(long memberId) { return token(memberId, TEST_CLOCK.instant()); }

    static String token(long memberId, Instant issuedAt) {
        try {
            var claims = Map.of("sub", Long.toString(memberId), "iss", "popeye-auth", "aud", "popeye-api",
                    "iat", issuedAt.getEpochSecond(), "exp", issuedAt.plusSeconds(120).getEpochSecond(),
                    "jti", UUID.randomUUID().toString());
            var encoder = Base64.getUrlEncoder().withoutPadding();
            String payload = encoder.encodeToString(JSON.writeValueAsBytes(Map.of("alg", "RS256", "typ", "JWT")))
                    + "." + encoder.encodeToString(JSON.writeValueAsBytes(claims));
            var signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(KEYS.getPrivate());
            signature.update(payload.getBytes(StandardCharsets.US_ASCII));
            return payload + "." + encoder.encodeToString(signature.sign());
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    private static KeyPair keyPair() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    private static Path keyDirectory() {
        try {
            var directory = Files.createTempDirectory("popeye-popup-create-test-");
            directory.toFile().deleteOnExit();
            return directory;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    private static Path pem(String file, String label, byte[] bytes) {
        try {
            Path path = KEY_DIR.resolve(file);
            Files.writeString(path, "-----BEGIN " + label + "-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(bytes)
                    + "\n-----END " + label + "-----\n", StandardCharsets.US_ASCII);
            path.toFile().deleteOnExit();
            return path;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    static final class MovingClock extends Clock {
        private final AtomicReference<Instant> instant = new AtomicReference<>(NOW);
        void set(Instant value) { instant.set(value); }
        @Override public Instant instant() { return instant.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) {
            var source = this;
            return new Clock() {
                @Override public Instant instant() { return source.instant(); }
                @Override public ZoneId getZone() { return zone; }
                @Override public Clock withZone(ZoneId other) { return source.withZone(other); }
            };
        }
    }
}
