package com.popeye.backend.member;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.anyString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Request validation needs real HTTP routing, but no database connection or authentication stubs. */
@SpringBootTest(properties = "spring.autoconfigure.exclude="
        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
        + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")
@AutoConfigureMockMvc
class LoginRequestValidationTests extends LoginContractSupport {
    private static final JsonMapper JSON = new JsonMapper();

    @Autowired MockMvc mvc;
    @MockitoBean JdbcClient jdbc;

    @BeforeEach
    void failClearlyIfInvalidInputReachesDatabase() {
        doThrow(new AssertionError("Invalid login input reached member lookup instead of returning 400"))
                .when(jdbc).sql(anyString());
    }

    static Stream<Arguments> emptyFields() {
        return Stream.of("email", "password").flatMap(field ->
                Stream.of("", " ", "\t\r\n").map(value -> Arguments.of(field, value)));
    }

    @ParameterizedTest
    @MethodSource("emptyFields")
    @DisplayName("빈 문자열과 공백뿐인 필드는 400과 해당 필드 오류를 반환한다")
    void rejectsEmptyOrWhitespaceFields(String field, String value) throws Exception {
        // Given
        var body = validRequest();
        body.put(field, value);
        // When / Then
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andDo(LoginRequestValidationTests::assertFieldErrorShape)
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("로그인 입력값을 확인해 주세요."))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem(field)))
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"email\":\"bad-email\",\"password\":\" \"}",
            "{\"email\":null,\"password\":null}"})
    @DisplayName("정상 역직렬화된 요청의 여러 값 오류는 순서와 관계없이 모두 반환한다")
    void collectsAllValueErrors(String body) throws Exception {
        // Given / When / Then
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andDo(LoginRequestValidationTests::assertFieldErrorShape)
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("로그인 입력값을 확인해 주세요."))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(containsInAnyOrder("email", "password")))
                .andExpect(jsonPath("$.fieldErrors[?(@.reason == '')]").isEmpty());
        verifyNoInteractions(jdbc);
    }

    static Stream<String> invalidEmails() {
        return Stream.of("bad-email", "a@@b", "a b@example.test", "@example.test",
                "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(62));
    }

    @ParameterizedTest
    @MethodSource("invalidEmails")
    @DisplayName("형식이 틀리거나 trim 후 254자를 초과한 이메일은 조회 전에 거절한다")
    void rejectsInvalidEmail(String email) throws Exception {
        // Given
        var body = validRequest();
        body.put("email", "  " + email + "  ");
        // When / Then
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andDo(LoginRequestValidationTests::assertFieldErrorShape)
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("email")));
        verifyNoInteractions(jdbc);
    }

    static Stream<Arguments> missingFields() {
        return Stream.of(Arguments.of("email", false), Arguments.of("email", true),
                Arguments.of("password", false), Arguments.of("password", true));
    }

    @ParameterizedTest
    @MethodSource("missingFields")
    @DisplayName("필수 입력 누락과 null은 DB 조회 전에 400과 필드 오류로 거절한다")
    void rejectsMissingRequiredFieldBeforeDatabaseAccess(String field, boolean explicitNull) throws Exception {
        // Given
        var body = validRequest();
        if (explicitNull) body.put(field, null);
        else body.remove(field);
        // When / Then
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andDo(LoginRequestValidationTests::assertFieldErrorShape)
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem(field)))
                .andExpect(jsonPath("$.message").value("로그인 입력값을 확인해 주세요."))
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "[]", "null", "", "123", "true", "\"text\""})
    @DisplayName("읽을 수 없거나 객체가 아닌 본문은 DB 조회 전에 400으로 거절한다")
    void rejectsUnreadableBodyBeforeDatabaseAccess(String body) throws Exception {
        // Given / When / Then
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andDo(LoginRequestValidationTests::assertFieldErrorShape)
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors").isArray())
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        verifyNoInteractions(jdbc);
    }

    static Stream<Arguments> wrongTypes() {
        return Stream.of("email", "password").flatMap(field ->
                Stream.of(123, true, Map.of("value", "invalid"), java.util.List.of("text"))
                        .map(value -> Arguments.of(field, value)));
    }

    @ParameterizedTest
    @MethodSource("wrongTypes")
    @DisplayName("숫자·불리언·객체·배열 필드를 문자열로 변환하지 않고 식별된 필드 오류를 반환한다")
    void rejectsNonStringFields(String field, Object value) throws Exception {
        // Given
        var body = validRequest();
        body.put(field, value);
        // When / Then
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andDo(LoginRequestValidationTests::assertFieldErrorShape)
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors").isArray())
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem(field)))
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        verifyNoInteractions(jdbc);
    }

    private Map<String, Object> validRequest() {
        var body = new LinkedHashMap<String, Object>();
        body.put("email", "api02-validation@example.test");
        body.put("password", "Example!123");
        return body;
    }

    private static void assertFieldErrorShape(org.springframework.test.web.servlet.MvcResult result) throws Exception {
        var errors = JSON.readTree(result.getResponse().getContentAsString()).path("fieldErrors");
        org.junit.jupiter.api.Assertions.assertTrue(errors.isArray());
        for (var error : errors) {
            org.junit.jupiter.api.Assertions.assertTrue(error.path("field").isString());
            org.junit.jupiter.api.Assertions.assertTrue(java.util.Set.of("email", "password")
                    .contains(error.path("field").asString()));
            org.junit.jupiter.api.Assertions.assertTrue(error.path("reason").isString());
            org.junit.jupiter.api.Assertions.assertFalse(error.path("reason").asString().isBlank());
        }
    }
}
