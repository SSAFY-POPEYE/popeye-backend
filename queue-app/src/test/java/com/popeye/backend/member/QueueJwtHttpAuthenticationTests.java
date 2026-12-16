package com.popeye.backend.member;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import com.popeye.queue.QueueApplication;
import com.popeye.web.ApiController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import com.popeye.auth.JwtHttpSecurity;
import com.popeye.auth.JwtTokenVerifier;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real core issuer is a TEST dependency; queue production must need only a public key. */
@SpringBootTest(classes = {QueueApplication.class, QueueJwtHttpAuthenticationTests.Probes.class}, properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
        "management.health.redis.enabled=false"})
@AutoConfigureMockMvc
class QueueJwtHttpAuthenticationTests {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);
    private static final Path DIRECTORY = temporaryDirectory();
    private static final KeyPair KEYS = keys();
    private static final Path PRIVATE = pem("private.pem", "PRIVATE KEY", KEYS.getPrivate().getEncoded());
    private static final Path PUBLIC = pem("public.pem", "PUBLIC KEY", KEYS.getPublic().getEncoded());
    private static final String TOKEN = new AccessTokenIssuer(CLOCK, PRIVATE.toString(), PUBLIC.toString(), "120s")
            .issue(42);

    @Autowired MockMvc mvc;
    @Autowired ApplicationContext context;
    @Autowired ProbeController probe;
    @TestBean(name = "applicationClock") Clock applicationClock;
    static Clock applicationClock() { return CLOCK; }

    @DynamicPropertySource
    static void publicKeyOnly(DynamicPropertyRegistry registry) {
        registry.add("popeye.auth.public-key-path", () -> PUBLIC.toString());
        registry.add("popeye.auth.private-key-path", () -> "");
    }

    @BeforeEach void resetProbe() { probe.calls.set(0); }

    @Test
    void acceptsActualCoreIssuedTokenWithoutPrivateKeyDatabaseOrSession() throws Exception {
        // Given / When / Then
        var result = mvc.perform(post("/api/__authentication_probe/post").header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memberId").value(42)).andReturn();
        assertNull(result.getRequest().getSession(false));
        assertNull(result.getResponse().getHeader("Set-Cookie"));
        assertEquals(0, context.getBeanNamesForType(AccessTokenIssuer.class).length);
        assertEquals(0, context.getBeanNamesForType(javax.sql.DataSource.class).length);
    }

    static Stream<Arguments> protectedRoutes() {
        return Stream.of(Arguments.of("POST", "/api/popups/12/queue/tickets"),
                Arguments.of("POST", "/api/popups/12/entry"),
                Arguments.of("POST", "/api/popups/12/entry/start"),
                Arguments.of("GET", "/api/popups/12/me"));
    }

    @ParameterizedTest @MethodSource("protectedRoutes")
    void rejectsMissingJwtBeforeQueueBusinessLogic(String method, String path) throws Exception {
        // Given / When / Then
        mvc.perform(request(org.springframework.http.HttpMethod.valueOf(method), path))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("로그인이 필요하거나 인증 정보가 유효하지 않습니다."))
                .andExpect(jsonPath("$.fieldErrors").isArray()).andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(header().string("WWW-Authenticate", "Bearer"));
        assertEquals(0, probe.calls.get());
    }

    @Test
    void rejectsMalformedJwtAndDoesNotReusePreviousAuthentication() throws Exception {
        // Given
        mvc.perform(post("/api/__authentication_probe/post").header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memberId").value(42));
        // When / Then
        mvc.perform(post("/api/__authentication_probe/post").header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/__authentication_probe/post")).andExpect(status().isUnauthorized());
        assertEquals(1, probe.calls.get());
    }

    @Test
    void commonQueueStatusRemainsPublicWithInvalidJwt() throws Exception {
        // Given / When / Then
        mvc.perform(get("/api/__authentication_probe/public").header("Authorization", "Bearer invalid"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.currentNumber").value(0));
    }

    @Test
    void keepsHealthPublicAndRejectsTheUnprefixedQueuePath() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/popups/12/queue/status")).andExpect(status().isUnauthorized());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probes {
        @Bean ProbeController queueAuthenticationProbe() { return new ProbeController(); }
        @Bean @Order(0)
        SecurityFilterChain authenticationProbeSecurity(HttpSecurity http, JwtTokenVerifier verifier) throws Exception {
            http.securityMatcher("/api/__authentication_probe/**");
            var paths = PathPatternRequestMatcher.withDefaults();
            return JwtHttpSecurity.build(http, verifier, "",
                    paths.matcher("/api/__authentication_probe/public"),
                    paths.matcher("/api/__authentication_probe/post"));
        }
    }

    @ApiController
    static class ProbeController {
        final AtomicInteger calls = new AtomicInteger();
        @PostMapping("/__authentication_probe/post")
        Map<String, Object> post(Principal principal) { return identity(principal); }
        @GetMapping("/__authentication_probe/public")
        Map<String, Object> status() { return Map.of("currentNumber", 0); }
        private Map<String, Object> identity(Principal principal) {
            calls.incrementAndGet();
            return Map.of("memberId", principal == null ? -1 : Long.parseLong(principal.getName()));
        }
    }

    private static Path temporaryDirectory() {
        try {
            var directory = Files.createTempDirectory("popeye-http-queue-keys-");
            directory.toFile().deleteOnExit();
            return directory;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }
    private static KeyPair keys() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }
    private static Path pem(String name, String label, byte[] encoded) {
        try {
            Path path = DIRECTORY.resolve(name);
            Files.writeString(path, "-----BEGIN " + label + "-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                    + "\n-----END " + label + "-----\n");
            path.toFile().deleteOnExit();
            return path;
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }
}
