package com.popeye.backend.member;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.junit.jupiter.api.AfterEach;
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
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class SignupApiTests {
    private static final String EMAIL = "api01-member@example.test";
    private static final String PASSWORD = "Example!123";
    private static final JsonMapper JSON = new JsonMapper();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary
        Clock signupTestClock() {
            // UTC is still December 10, while Seoul is already December 11.
            return Clock.fixed(Instant.parse("2026-12-10T16:00:00Z"), ZoneId.of("UTC"));
        }
    }

    @AfterEach
    void cleanUpCreatedMembers() {
        jdbc.sql("DELETE FROM users WHERE email LIKE 'api01-%'").update();
    }

    @Test
    void createsMemberWithTrimmedEmailAndReturnsOnlyMemberId() throws Exception {
        // Given
        var body = validRequest();
        body.put("email", "  " + EMAIL + "  ");
        // When
        var response = mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn().getResponse();
        // Then
        var json = JSON.readTree(response.getContentAsString());
        long memberId = json.get("memberId").asLong();
        assertTrue(memberId > 0);
        assertEquals(1, json.size());
        var row = jdbc.sql("SELECT email, name, birth_date, gender, phone FROM users WHERE id = ?")
                .param(memberId).query().singleRow();
        assertEquals(EMAIL, row.get("email"));
        assertEquals("가입회원", row.get("name"));
        assertEquals("2000-01-01", row.get("birth_date").toString());
        assertEquals("UNDISCLOSED", row.get("gender"));
        assertEquals("01012345678", row.get("phone"));
    }

    @Test
    void reportsAllMissingFieldsAndDoesNotSaveMember() throws Exception {
        // Given
        long before = countMembers();
        // When / Then
        mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(
                        hasItems("email", "password", "name", "birthDate", "gender", "phone")));
        assertEquals(before, countMembers());
    }

    static Stream<Arguments> invalidFields() {
        return Stream.of(
                Arguments.of("email", "bad-email"), Arguments.of("email", " "),
                Arguments.of("email", "api01-" + "a".repeat(240) + "@example.test"),
                Arguments.of("password", "1234567"), Arguments.of("password", "a".repeat(17)),
                Arguments.of("password", "abcd efgh"), Arguments.of("password", "비밀번호12345"),
                Arguments.of("password", "abcd\tefgh"), Arguments.of("password", "abcd\nefgh"),
                Arguments.of("name", "  "), Arguments.of("name", "a".repeat(101)),
                Arguments.of("birthDate", "2026-12-11"), Arguments.of("birthDate", "2026-12-12"),
                Arguments.of("birthDate", "2026-02-30"), Arguments.of("birthDate", "invalid"),
                Arguments.of("gender", "OTHER"), Arguments.of("gender", "male"),
                Arguments.of("phone", "010-1234-5678"), Arguments.of("phone", "123456789"),
                Arguments.of("phone", "123456789012"), Arguments.of("phone", "０１０１２３４５６７８"));
    }

    @ParameterizedTest @MethodSource("invalidFields")
    void rejectsInvalidFieldWithoutSavingMember(String field, String value) throws Exception {
        // Given
        var body = validRequest();
        body.put(field, value);
        long before = countMembers();
        // When / Then
        mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem(field)));
        assertEquals(before, countMembers());
    }

    @ParameterizedTest @ValueSource(strings = {"12345678", "abcdefghijklmnop", "!@#$%^&*", "ABCDEFGH"})
    void acceptsPasswordLengthBoundariesWithoutRequiringCharacterCombinations(String password) throws Exception {
        // Given
        var body = validRequest();
        body.put("password", password);
        // When / Then
        mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(body))).andExpect(status().isCreated());
    }

    @ParameterizedTest @ValueSource(strings = {"FEMALE", "MALE", "UNDISCLOSED"})
    void acceptsExistingGenderValuesAndYesterdayInSeoul(String gender) throws Exception {
        // Given
        var body = validRequest();
        body.put("gender", gender);
        body.put("birthDate", "2026-12-10");
        body.put("phone", "0212345678");
        // When / Then
        mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(body))).andExpect(status().isCreated());
    }

    @Test
    void rejectsRepeatAndCaseVariantEmailsAsDuplicates() throws Exception {
        // Given
        mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(validRequest()))).andExpect(status().isCreated());
        // When / Then
        for (String email : List.of(EMAIL, "  API01-MEMBER@EXAMPLE.TEST  ")) {
            var body = validRequest();
            body.put("email", email);
            mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                            .content(JSON.writeValueAsString(body)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("EMAIL_DUPLICATED"))
                    .andExpect(jsonPath("$.fieldErrors").isEmpty());
        }
        assertEquals(1L, jdbc.sql("SELECT COUNT(*) FROM users WHERE email = ?")
                .param(EMAIL).query(Long.class).single());
    }

    @Test
    void concurrentDuplicateSignupsCreateExactlyOneMember() throws Exception {
        // Given
        var start = new CountDownLatch(1);
        String body = JSON.writeValueAsString(validRequest());
        var statuses = new ArrayList<Integer>();
        // When
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 4; i++) {
                futures.add(executor.submit(() -> {
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    return mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            for (var future : futures) statuses.add(future.get(30, TimeUnit.SECONDS));
        }
        // Then
        assertEquals(1, statuses.stream().filter(s -> s == 201).count());
        assertEquals(3, statuses.stream().filter(s -> s == 409).count());
        assertEquals(1L, jdbc.sql("SELECT COUNT(*) FROM users WHERE email = ?")
                .param(EMAIL).query(Long.class).single());
    }

    @Test
    void storesSaltedPbkdf2Sha256HashesThatCanVerifyTheOriginalPassword() throws Exception {
        // Given
        var hashes = new ArrayList<String>();
        // When
        for (String email : List.of(EMAIL, "api01-second@example.test")) {
            var body = validRequest();
            body.put("email", email);
            mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON)
                    .content(JSON.writeValueAsString(body))).andExpect(status().isCreated());
            hashes.add(jdbc.sql("SELECT password_hash FROM users WHERE email = ?")
                    .param(email).query(String.class).single());
        }
        // Then
        assertNotEquals(hashes.get(0), hashes.get(1));
        for (String encoded : hashes) {
            assertFalse(encoded.contains(PASSWORD));
            assertTrue(encoded.length() <= 255);
            String[] parts = encoded.split("\\$");
            assertEquals(4, parts.length);
            assertEquals("pbkdf2-sha256", parts[0]);
            int iterations = Integer.parseInt(parts[1]);
            assertTrue(iterations >= 600_000);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            assertTrue(salt.length >= 16);
            assertEquals(32, expected.length);
            var specification = new PBEKeySpec(PASSWORD.toCharArray(), salt, iterations, 256);
            try {
                assertArrayEquals(expected, SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(specification).getEncoded());
            } finally {
                specification.clearPassword();
            }
        }
    }

    @Test
    void returnsValidationErrorForMalformedJson() throws Exception {
        // Given
        long before = countMembers();
        // When / Then
        mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertEquals(before, countMembers());
    }

    private Map<String, Object> validRequest() {
        var body = new LinkedHashMap<String, Object>();
        body.put("email", EMAIL);
        body.put("password", PASSWORD);
        body.put("name", "가입회원");
        body.put("birthDate", "2000-01-01");
        body.put("gender", "UNDISCLOSED");
        body.put("phone", "01012345678");
        return body;
    }

    private long countMembers() {
        return jdbc.sql("SELECT COUNT(*) FROM users").query(Long.class).single();
    }
}
