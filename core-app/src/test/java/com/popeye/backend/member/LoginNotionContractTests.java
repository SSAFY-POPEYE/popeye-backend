package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.sql.ResultSet;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real controller/service/JWT issuer with controlled member storage. API-02 / FN-02, Refs #66. */
@SpringBootTest(properties = "spring.autoconfigure.exclude=" + LoginContractSupport.EXCLUDED_DATABASE)
@AutoConfigureMockMvc
class LoginNotionContractTests extends LoginContractSupport {
    private static final long MEMBER_ID = 9007199254740993L;
    private static final String BODY = "{\"email\":\"member@example.test\",\"password\":\"Example!123\"}";
    @Autowired MockMvc mvc;
    @MockitoBean JdbcClient jdbc;
    @MockitoBean PasswordHash passwords;
    @TestBean(name = "applicationClock") java.time.Clock applicationClock;
    static java.time.Clock applicationClock() { return CLOCK; }
    private ResultSet member;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void prepareExistingMember() throws Exception {
        var statement = mock(JdbcClient.StatementSpec.class);
        member = mock(ResultSet.class);
        when(member.getLong("id")).thenReturn(MEMBER_ID);
        when(member.getString("password_hash")).thenReturn("stored-hash");
        when(member.getString("name")).thenReturn("Member");
        when(member.getString("role")).thenReturn("USER");
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.param(anyString(), any())).thenReturn(statement);
        doAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(0);
            Object storedMember = mapper.mapRow(member, 0);
            var result = mock(JdbcClient.MappedQuerySpec.class);
            when(result.optional()).thenReturn(Optional.of(storedMember));
            return result;
        }).when(statement).query(any(RowMapper.class));
        when(passwords.matches("Example!123", "stored-hash")).thenReturn(true);
    }

    @ParameterizedTest @ValueSource(strings = {"USER", "ADMIN"})
    void returnsExactEnvelopeAndLargeStringMemberIdWithStoredRole(String role) throws Exception {
        // Given
        when(member.getString("role")).thenReturn(role);
        // When
        var result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andReturn();
        // Then: assert the body independently of cache headers to expose both contract differences.
        var response = JSON.readTree(result.getResponse().getContentAsString());
        assertEquals("LOGIN_COMPLETED", response.path("code").asString());
        assertEquals(2, response.size());
        var data = response.path("data");
        assertEquals(4, data.size());
        assertTrue(data.path("accessToken").isString());
        assertFalse(data.path("accessToken").asString().isBlank());
        assertEquals("Bearer", data.path("tokenType").asString());
        assertTrue(data.path("expiresInSeconds").isIntegralNumber());
        assertEquals(TEST_TTL_SECONDS, data.path("expiresInSeconds").asLong());
        var returnedMember = data.path("member");
        assertEquals(3, returnedMember.size());
        assertTrue(returnedMember.path("memberId").isString());
        assertEquals("9007199254740993", returnedMember.path("memberId").asString());
        assertEquals("Member", returnedMember.path("name").asString());
        assertEquals(role, returnedMember.path("role").asString());
        assertNull(result.getRequest().getSession(false));
        assertNull(result.getResponse().getHeader("Set-Cookie"));
    }

    @Test
    void responseLifetimeMatchesConfiguredTtlAndIndependentlyVerifiedRs256Jwt() throws Exception {
        // Given / When
        var result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andReturn();
        // Then
        var data = JSON.readTree(result.getResponse().getContentAsString()).path("data");
        assertTrue(data.path("accessToken").isString(), "Token must be inside data");
        var segments = data.path("accessToken").asString().split("\\.");
        assertEquals(3, segments.length);
        var decoder = Base64.getUrlDecoder();
        assertEquals("RS256", JSON.readTree(decoder.decode(segments[0])).path("alg").asString());
        var claims = JSON.readTree(decoder.decode(segments[1]));
        assertEquals(Long.toString(MEMBER_ID), claims.path("sub").asString());
        assertEquals(NOW.getEpochSecond(), claims.path("iat").asLong());
        assertEquals(TEST_TTL_SECONDS, claims.path("exp").asLong() - claims.path("iat").asLong());
        assertEquals(TEST_TTL_SECONDS, data.path("expiresInSeconds").asLong());
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(KEYS.getPublic());
        verifier.update((segments[0] + "." + segments[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(decoder.decode(segments[2])));
    }

    @Test
    void successfulLoginExplicitlyDisablesCachingWithoutCreatingSessionOrCookie() throws Exception {
        // Given / When / Then
        var result = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("Set-Cookie")).andReturn();
        assertNull(result.getRequest().getSession(false));
    }
}
