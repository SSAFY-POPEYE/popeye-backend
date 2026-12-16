package com.popeye.backend.member;

import java.security.Principal;
import java.sql.ResultSet;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import com.popeye.web.ApiController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.bind.annotation.*;
import com.popeye.backend.popup.service.PopupDetailService;
import com.popeye.backend.popup.service.PopupListService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** HTTP authentication contract only. Probe controllers never implement business authorization. */
@SpringBootTest(properties = {"spring.autoconfigure.exclude=" + LoginContractSupport.EXCLUDED_DATABASE,
        "management.health.redis.enabled=false"})
@AutoConfigureMockMvc
@Import(JwtHttpAuthenticationTests.Probes.class)
class JwtHttpAuthenticationTests extends LoginContractSupport {
    private static final String ORIGIN = "https://frontend.example.test";
    private static final String PROTECTED = "/api/__authentication_probe/get";
    private static final String MESSAGE = "로그인이 필요하거나 인증 정보가 유효하지 않습니다.";
    @Autowired MockMvc mvc;
    @Autowired AccessTokenIssuer issuer;
    @Autowired ProbeController probe;
    @MockitoBean JdbcClient jdbc;
    @MockitoBean PasswordHash passwords;
    @MockitoBean PopupListService popups;
    @MockitoBean PopupDetailService popupDetail;
    @MockitoBean org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory redis;
    @TestBean(name = "applicationClock") java.time.Clock applicationClock;
    static java.time.Clock applicationClock() { return CLOCK; }

    @DynamicPropertySource
    static void cors(DynamicPropertyRegistry registry) {
        registry.add("popeye.auth.cors.allowed-origins", () -> ORIGIN);
    }

    @BeforeEach
    void resetProbeAndPrepareMissingDetail() {
        probe.calls.set(0);
        when(popupDetail.findDetail(anyLong())).thenReturn(Optional.empty());
        clearInvocations(redis);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void actualLoginResponseTokenAuthenticatesAnotherApiAndInjectsMemberId() throws Exception {
        // Given: real login controller/service/issuer; only database and password derivation are controlled.
        var statement = mock(JdbcClient.StatementSpec.class);
        var row = mock(ResultSet.class);
        when(row.getLong("id")).thenReturn(42L);
        when(row.getString("password_hash")).thenReturn("stored-hash");
        when(row.getString("name")).thenReturn("Member");
        when(row.getString("role")).thenReturn("USER");
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.param(anyString(), any())).thenReturn(statement);
        doAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(0);
            Object member = mapper.mapRow(row, 0);
            var mapped = mock(JdbcClient.MappedQuerySpec.class);
            when(mapped.optional()).thenReturn(Optional.of(member));
            return mapped;
        }).when(statement).query(any(RowMapper.class));
        when(passwords.matches("Example!123", "stored-hash")).thenReturn(true);
        var loggedIn = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"member@example.test\",\"password\":\"Example!123\"}"))
                .andExpect(status().isOk()).andReturn();
        String token = JSON.readTree(loggedIn.getResponse().getContentAsString()).path("data").path("accessToken").asString();
        clearInvocations(jdbc, passwords);
        // When / Then
        var result = mvc.perform(get(PROTECTED).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memberId").value(42))
                .andExpect(jsonPath("$.subject").value("42")).andReturn();
        assertNull(result.getRequest().getSession(false));
        assertNull(result.getResponse().getHeader("Set-Cookie"));
        verifyNoInteractions(jdbc, passwords, redis);
    }

    static Stream<Arguments> protectedRoutes() {
        return Stream.of(Arguments.of("GET", "/api/members/me/reservations"),
                Arguments.of("GET", "/api/reservations/12"), Arguments.of("GET", "/api/host/popups"),
                Arguments.of("GET", "/api/host/popups/12"), Arguments.of("POST", "/api/host/popups"),
                Arguments.of("POST", "/api/popups/12/reservations"),
                Arguments.of("GET", "/api/popups/12/time-slots"));
    }

    @ParameterizedTest @MethodSource("protectedRoutes")
    void missingTokenReturnsUniform401BeforeBusinessCode(String method, String path) throws Exception {
        // Given / When / Then
        var request = request(org.springframework.http.HttpMethod.valueOf(method), path)
                .contentType(MediaType.APPLICATION_JSON).content("{}");
        expectUnauthorized(mvc.perform(request));
        assertEquals(0, probe.calls.get());
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest @ValueSource(strings = {"", "Bearer", "Bearer ", "Basic abc", "Bearer a.b.c",
            "Bearer one,two"})
    void rejectsMalformedAuthorization(String header) throws Exception {
        // Given / When / Then
        expectUnauthorized(mvc.perform(get(PROTECTED).header("Authorization", header)));
        assertEquals(0, probe.calls.get());
        verifyNoInteractions(jdbc);
    }

    @Test
    void rejectsDuplicateAuthorizationHeaders() throws Exception {
        // Given
        String token = issuer.issue(42);
        // When / Then
        expectUnauthorized(mvc.perform(get(PROTECTED).header("Authorization", "Bearer " + token, "Bearer " + token)));
        assertEquals(0, probe.calls.get());
    }

    @ParameterizedTest @ValueSource(strings = {"expired", "other-key", "wrong-audience", "tampered"})
    void rejectsInvalidJwtBeforeBusinessCode(String kind) throws Exception {
        // Given
        var claims = claims();
        if (kind.equals("expired")) {
            claims.put("iat", NOW.minusSeconds(300).getEpochSecond());
            claims.put("exp", NOW.minusSeconds(30).getEpochSecond());
        }
        if (kind.equals("wrong-audience")) claims.put("aud", "other-api");
        String token = kind.equals("other-key")
                ? signedToken(Map.of("alg", "RS256", "typ", "JWT"), claims, keyPair("RSA", 2048))
                : signedToken(claims);
        if (kind.equals("tampered")) {
            String valid = token;
            claims.put("sub", "99");
            String changed = signedToken(claims);
            token = changed.substring(0, changed.lastIndexOf('.') + 1) + valid.substring(valid.lastIndexOf('.') + 1);
        }
        // When / Then
        expectUnauthorized(mvc.perform(get(PROTECTED).header("Authorization", "Bearer " + token)));
        assertEquals(0, probe.calls.get());
        verifyNoInteractions(jdbc);
    }

    @Test
    void authenticatesBeforeParsingProtectedRequestBody() throws Exception {
        // Given / When / Then
        expectUnauthorized(mvc.perform(post("/api/host/popups").contentType(MediaType.APPLICATION_JSON).content("{")));
        assertEquals(0, probe.calls.get());
    }

    @Test
    void clearsAuthenticationBetweenRequests() throws Exception {
        // Given / When / Then
        mvc.perform(get(PROTECTED).header("Authorization", "Bearer " + issuer.issue(42)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memberId").value(42));
        expectUnauthorized(mvc.perform(get(PROTECTED)));
        expectUnauthorized(mvc.perform(get(PROTECTED).header("Authorization", "Bearer invalid")));
        mvc.perform(get(PROTECTED).header("Authorization", "Bearer " + issuer.issue(43)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memberId").value(43));
        assertEquals(2, probe.calls.get());
        verifyNoInteractions(jdbc);
    }

    @Test
    void validHeaderTokenAllowsPostWithoutSessionOrCsrfToken() throws Exception {
        // Given / When / Then
        var result = mvc.perform(post("/api/__authentication_probe/post").header("Authorization", "Bearer " + issuer.issue(42))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memberId").value(42)).andReturn();
        assertNull(result.getRequest().getSession(false));
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest @ValueSource(strings = {"absent", "invalid", "expired"})
    void publicListIgnoresAnyAuthenticationHeader(String kind) throws Exception {
        // Given
        var request = get("/api/popups");
        if (!kind.equals("absent")) request.header("Authorization", "Bearer " +
                (kind.equals("invalid") ? "invalid" : expiredToken()));
        // When / Then
        mvc.perform(request).andExpect(status().isOk());
        verify(popups).findPage(anyInt(), anyInt());
    }

    @ParameterizedTest @ValueSource(strings = {"/popups", "/api/api/popups"})
    void businessApiHasNoLegacyOrDoublePrefixAlias(String path) throws Exception {
        expectUnauthorized(mvc.perform(get(path)));
        mvc.perform(get(path).header("Authorization", "Bearer " + issuer.issue(42)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(popups);
    }

    @Test
    void healthAndSwaggerStayAtTheirExistingUrls() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/swagger-ui/index.html"));
    }

    @ParameterizedTest @ValueSource(strings = {"/api/auth/login", "/api/auth/signup"})
    void staleTokenDoesNotPreventPublicCredentialSubmission(String path) throws Exception {
        // Given / When / Then: existing input validation remains responsible for the empty form.
        mvc.perform(post(path).header("Authorization", "Bearer invalid")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        verifyNoInteractions(jdbc);
    }

    static Stream<Arguments> publicDetailAndTimeRoutes() {
        return Stream.of(Arguments.of("/api/popups/12", 404), Arguments.of("/api/server-time", 200));
    }

    @ParameterizedTest @MethodSource("publicDetailAndTimeRoutes")
    void publicDetailAndTimeIgnoreInvalidJwt(String path, int expectedStatus) throws Exception {
        // Given / When / Then: exercise actual public controllers; a missing detail stays 404, not 401.
        mvc.perform(get(path).header("Authorization", "Bearer invalid"))
                .andExpect(status().is(expectedStatus));
        if (path.equals("/api/popups/12")) {
            verify(popupDetail).findDetail(12L);
        }
        verifyNoInteractions(jdbc, redis);
    }

    @Test
    void corsPreflightDoesNotRequireJwt() throws Exception {
        // Given / When / Then
        mvc.perform(options("/api/host/popups").header("Origin", ORIGIN)
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type,idempotency-key,x-entry-token"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                .andExpect(header().exists("Access-Control-Allow-Headers"));
        assertEquals(0, probe.calls.get());
    }

    @Test
    void corsAllowsFrontendToReadAuthenticationFailure() throws Exception {
        // Given / When / Then
        expectUnauthorized(mvc.perform(get(PROTECTED).header("Origin", ORIGIN)))
                .andExpect(header().string("Access-Control-Allow-Origin", ORIGIN));
    }

    @Test
    void corsRejectsUnconfiguredOrigin() throws Exception {
        // Given / When / Then
        mvc.perform(options("/api/host/popups").header("Origin", "https://untrusted.example.test")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void queryParameterDoesNotAuthenticateRequest() throws Exception {
        // Given / When / Then
        expectUnauthorized(mvc.perform(get(PROTECTED).param("access_token", issuer.issue(42))));
        assertEquals(0, probe.calls.get());
    }

    @Test
    void cookieAndJsonBodyCannotReplaceAuthorizationHeader() throws Exception {
        // Given
        String token = issuer.issue(42);
        // When / Then
        expectUnauthorized(mvc.perform(get(PROTECTED)
                .cookie(new jakarta.servlet.http.Cookie("accessToken", token))));
        expectUnauthorized(mvc.perform(post("/api/host/popups").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("accessToken", token)))));
        assertEquals(0, probe.calls.get());
    }

    @Test
    void unclassifiedEndpointsAreNotPublicEvenWhenAControllerExists() throws Exception {
        // Given / When / Then
        expectUnauthorized(mvc.perform(get("/api/__authentication_probe/unclassified")));
        mvc.perform(get("/api/__authentication_probe/unclassified")
                        .header("Authorization", "Bearer " + issuer.issue(42)))
                .andExpect(status().isForbidden());
        assertEquals(0, probe.calls.get());
    }

    @Test
    void publicGetRuleDoesNotExposeOtherMethodsOnSamePath() throws Exception {
        // Given / When / Then
        expectUnauthorized(mvc.perform(post("/api/popups").contentType(MediaType.APPLICATION_JSON).content("{}")));
        verifyNoInteractions(jdbc, redis);
    }

    @Test
    void timeSlotsDoNotAdvertiseARetryWhenEntryVerificationIsNotImplemented() throws Exception {
        mvc.perform(get("/api/popups/12/time-slots")
                        .header("Authorization", "Bearer " + issuer.issue(42))
                        .header("X-Entry-Token", "entry-token"))
                .andExpect(status().isNotImplemented())
                .andExpect(jsonPath("$.code").value("NOT_IMPLEMENTED"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("Retry-After"));
        verifyNoInteractions(jdbc, redis);
    }

    private static String expiredToken() {
        var claims = claims();
        claims.put("iat", NOW.minusSeconds(300).getEpochSecond());
        claims.put("exp", NOW.minusSeconds(30).getEpochSecond());
        return signedToken(claims);
    }

    private ResultActions expectUnauthorized(ResultActions result) throws Exception {
        return result.andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value(MESSAGE))
                .andExpect(jsonPath("$.fieldErrors").isArray()).andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().doesNotExist("Location"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probes {
        @Bean ProbeController authenticationProbeController() { return new ProbeController(); }
        // Keep identity propagation separate from the real API-15/17 business mappings.
        @Bean
        @org.springframework.core.annotation.Order(0)
        @org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(
                type = org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
        org.springframework.security.web.SecurityFilterChain postProbeSecurity(
                org.springframework.security.config.annotation.web.builders.HttpSecurity http,
                AccessTokenVerifier verifier) throws Exception {
            var patterns = org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.withDefaults();
            var path = new org.springframework.security.web.util.matcher.OrRequestMatcher(
                    patterns.matcher("/api/__authentication_probe/post"), patterns.matcher("/api/__authentication_probe/get"));
            return com.popeye.auth.JwtHttpSecurity.build(http.securityMatcher(path), verifier, ORIGIN,
                    request -> false, path);
        }
    }

    @ApiController
    static class ProbeController {
        final AtomicInteger calls = new AtomicInteger();
        @GetMapping({"/__authentication_probe/get",
                "/__authentication_probe/unclassified"})
        Map<String, Object> get(@AuthenticationPrincipal Object identity, Principal principal) {
            return identity(identity, principal);
        }
        @PostMapping("/__authentication_probe/post")
        Map<String, Object> post(@RequestBody Map<String, Object> body,
                                @AuthenticationPrincipal Object identity, Principal principal) {
            return identity(identity, principal);
        }
        private Map<String, Object> identity(Object identity, Principal principal) {
            calls.incrementAndGet();
            if (principal == null) return Map.of("memberId", -1, "subject", "anonymous");
            try {
                long memberId = ((Number) identity.getClass().getMethod("memberId").invoke(identity)).longValue();
                return Map.of("memberId", memberId, "subject", principal.getName());
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException("Authenticated principal must expose memberId()", exception);
            }
        }
    }
}
