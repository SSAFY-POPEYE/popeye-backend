package com.popeye.backend.member;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.context.bean.override.convention.TestBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** API-02 / FN-02, Refs #15, #66. Tests the real HTTP mapping; no login stubs. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LoginApiTests extends LoginContractSupport {
    private static final String PASSWORD = "Example!123";
    private static final String NAME = "Login Test Member";
    private static final JsonMapper JSON = new JsonMapper();
    private static final String PASSWORD_HASH = fixturePasswordHash();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @TestBean(name = "applicationClock") java.time.Clock applicationClock;
    static java.time.Clock applicationClock() { return CLOCK; }

    private String email;
    private long memberId;

    @BeforeEach
    void insertExistingMember() {
        email = "api02-" + UUID.randomUUID() + "@example.test";
        jdbc.sql("""
                INSERT INTO users (email, password_hash, name, birth_date, gender, phone)
                VALUES (?, ?, ?, '2000-01-01', 'UNDISCLOSED', '01012345678')
                """).param(email).param(PASSWORD_HASH).param(NAME).update();
        memberId = jdbc.sql("SELECT id FROM users WHERE email = ?")
                .param(email).query(Long.class).single();
    }

    @Test
    @DisplayName("인증 헤더 없이 올바른 이메일과 비밀번호로 로그인하면 토큰과 해당 회원 정보를 반환한다")
    void logsInWithoutAuthorizationHeader() throws Exception {
        // Given
        var credentials = credentials(email, PASSWORD);
        // When
        var response = login(credentials).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn().getResponse();
        // Then
        assertLoginResponse(JSON.readTree(response.getContentAsString()));
    }

    @Test
    void returnsStoredAdminRoleOnLogin() throws Exception {
        jdbc.sql("UPDATE users SET role = 'ADMIN' WHERE id = ?").param(memberId).update();

        login(credentials(email, PASSWORD)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.member.role").value("ADMIN"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "ADMIN ", "HOST"})
    void databaseRejectsInvalidRoles(String role) {
        var exception = assertThrows(DataAccessException.class,
                () -> jdbc.sql("UPDATE users SET role = ? WHERE id = ?").param(role).param(memberId).update());

        var cause = assertInstanceOf(SQLException.class, exception.getMostSpecificCause());
        assertEquals(3819, cause.getErrorCode(), "MySQL check constraint violation");
    }

    @ParameterizedTest
    @ValueSource(strings = {"WrongPass!123", "example!123", " Example!123", "Example!123 ",
            "x", "12345678901234567", "한글", "ab\tcd"})
    @DisplayName("다르거나 대소문자·앞뒤 공백을 바꾼 비밀번호는 401 LOGIN_FAILED로 거절한다")
    void rejectsWrongPasswordWithoutTransformingIt(String password) throws Exception {
        // Given
        var credentials = credentials(email, password);
        // When / Then
        expectLoginFailure(login(credentials));
        assertStoredMemberUnchanged();
    }

    @Test
    @DisplayName("존재하지 않는 이메일로 로그인해도 회원을 만들지 않고 401 LOGIN_FAILED를 반환한다")
    void rejectsUnknownEmailWithoutCreatingMember() throws Exception {
        // Given
        String unknownEmail = "missing-" + UUID.randomUUID() + "@example.test";
        // When / Then
        expectLoginFailure(login(credentials(unknownEmail, PASSWORD)));
        assertEquals(0L, jdbc.sql("SELECT COUNT(*) FROM users WHERE email = ?")
                .param(unknownEmail).query(Long.class).single());
    }

    @Test
    @DisplayName("없는 이메일과 잘못된 비밀번호의 오류 내용은 같아서 계정 존재 여부를 노출하지 않는다")
    void doesNotRevealWhichCredentialWasWrong() throws Exception {
        // Given
        var wrongPassword = credentials(email, "WrongPass!123");
        var unknownEmail = credentials("missing-" + UUID.randomUUID() + "@example.test", PASSWORD);
        // When
        var first = expectLoginFailure(login(wrongPassword)).andReturn().getResponse();
        var second = expectLoginFailure(login(unknownEmail)).andReturn().getResponse();
        // Then
        var firstJson = JSON.readTree(first.getContentAsString());
        var secondJson = JSON.readTree(second.getContentAsString());
        assertEquals(firstJson.get("code"), secondJson.get("code"));
        assertEquals(firstJson.get("message"), secondJson.get("message"));
        assertEquals(firstJson.get("fieldErrors"), secondJson.get("fieldErrors"));
    }

    @Test
    @DisplayName("같은 요청을 연속으로 보내면 같은 회원과 새 토큰을 반환하고 회원·예약을 추가하지 않는다")
    void repeatedLoginReturnsNewTokensWithoutCreatingMembersOrReservations() throws Exception {
        // Given
        long membersBefore = count("users");
        long reservationsBefore = count("reservations");
        // When
        var first = login(credentials(email, PASSWORD)).andExpect(status().isOk())
                .andReturn().getResponse();
        var second = login(credentials(email, PASSWORD)).andExpect(status().isOk())
                .andReturn().getResponse();
        // Then
        var firstJson = JSON.readTree(first.getContentAsString());
        var secondJson = JSON.readTree(second.getContentAsString());
        assertLoginResponse(firstJson);
        assertLoginResponse(secondJson);
        assertNotEquals(firstJson.path("data").path("accessToken").asString(), secondJson.path("data").path("accessToken").asString());
        assertEquals(membersBefore, count("users"));
        assertEquals(reservationsBefore, count("reservations"));
        assertStoredMemberUnchanged();
    }

    @Test
    void logsInWithAnAccountStoredByRealSignup() throws Exception {
        // Given
        String registeredEmail = "signup-api02-" + UUID.randomUUID() + "@example.test";
        var signup = new LinkedHashMap<String, Object>();
        signup.put("email", registeredEmail);
        signup.put("password", PASSWORD);
        signup.put("name", "가입회원");
        signup.put("birthDate", "2000-01-01");
        signup.put("gender", "UNDISCLOSED");
        signup.put("phone", "01012345678");
        var registered = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(signup)))
                .andExpect(status().isCreated()).andReturn().getResponse();
        long registeredId = JSON.readTree(registered.getContentAsString()).path("data").path("memberId").asLong();
        // When / Then
        login(credentials(registeredEmail, PASSWORD)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.member.memberId").value(Long.toString(registeredId)))
                .andExpect(jsonPath("$.data.member.name").value("가입회원"))
                .andExpect(jsonPath("$.data.member.role").value("USER"))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());
    }

    @Test
    void trimsEmailAndLooksItUpWithoutCaseSensitivity() throws Exception {
        // Given
        var body = credentials(" \t" + email.toUpperCase(java.util.Locale.ROOT) + "\r\n", PASSWORD);
        // When / Then
        var response = login(body).andExpect(status().isOk()).andReturn().getResponse();
        assertLoginResponse(JSON.readTree(response.getContentAsString()));
    }

    @Test
    void accepts254CharacterEmailAfterTrimming() throws Exception {
        // Given
        String boundary = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61);
        assertEquals(254, boundary.length());
        jdbc.sql("UPDATE users SET email = ? WHERE id = ?").param(boundary).param(memberId).update();
        // When / Then
        login(credentials("  " + boundary + "  ", PASSWORD)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.member.memberId").value(Long.toString(memberId)));
    }

    @Test
    void acceptsDomainWithoutDot() throws Exception {
        // Given
        String dotless = "api02-" + UUID.randomUUID() + "@b";
        jdbc.sql("UPDATE users SET email = ? WHERE id = ?").param(dotless).param(memberId).update();
        // When / Then
        login(credentials(dotless, PASSWORD)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.member.memberId").value(Long.toString(memberId)));
    }

    @ParameterizedTest @ValueSource(strings = {"x", "12345678901234567", "한글", "ab\tcd", " padded "})
    void verifiesNonblankBcryptPasswordWithoutApplyingSignupRules(String password) throws Exception {
        // Given
        jdbc.sql("UPDATE users SET password_hash = ? WHERE id = ?")
                .param(fixturePasswordHash(password)).param(memberId).update();
        // When / Then
        login(credentials(email, password)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.member.memberId").value(Long.toString(memberId)));
    }

    private ResultActions login(Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(body)))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    private ResultActions expectLoginFailure(ResultActions result) throws Exception {
        return result.andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.code").value("LOGIN_FAILED"))
                .andExpect(jsonPath("$.message").value("이메일 또는 비밀번호가 맞지 않아요"))
                .andExpect(jsonPath("$.fieldErrors").isArray())
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(jsonPath("$.data.accessToken").doesNotExist())
                .andExpect(jsonPath("$.member").doesNotExist());
    }

    private void assertLoginResponse(JsonNode response) {
        assertEquals("LOGIN_COMPLETED", response.path("code").asString());
        assertEquals(2, response.size(), "Only code and data belong at the top level");
        var data = response.path("data");
        assertEquals(4, data.size(), "Only accessToken, tokenType, expiresInSeconds and member");
        assertTrue(data.path("accessToken").isString());
        assertFalse(data.path("accessToken").asString().isBlank());
        assertEquals("Bearer", data.path("tokenType").asString());
        assertTrue(data.path("expiresInSeconds").isIntegralNumber());
        assertEquals(TEST_TTL_SECONDS, data.path("expiresInSeconds").asLong());
        var member = data.path("member");
        assertTrue(member.path("memberId").isString());
        assertEquals(Long.toString(memberId), member.path("memberId").asString());
        assertEquals(NAME, member.get("name").asString());
        assertEquals("USER", member.path("role").asString());
        assertEquals(3, member.size(), "Member response must contain only memberId, name, and role");
    }

    private void assertStoredMemberUnchanged() {
        var member = jdbc.sql("SELECT email, password_hash, name FROM users WHERE id = ?")
                .param(memberId).query().singleRow();
        assertEquals(email, member.get("email"));
        assertEquals(PASSWORD_HASH, member.get("password_hash"));
        assertEquals(NAME, member.get("name"));
    }

    private long count(String table) {
        // Only hard-coded test table names are passed by the caller.
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    private static Map<String, Object> credentials(String email, String password) {
        var body = new LinkedHashMap<String, Object>();
        body.put("email", email);
        body.put("password", password);
        return body;
    }

    private static String fixturePasswordHash() {
        return fixturePasswordHash(PASSWORD);
    }

    private static String fixturePasswordHash(String password) {
        return BcryptTestPasswords.encode(password);
    }
}
