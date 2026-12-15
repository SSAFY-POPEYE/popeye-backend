package com.popeye.backend.member;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.autoconfigure.exclude=" + LoginContractSupport.EXCLUDED_DATABASE)
@AutoConfigureMockMvc
class LoginPasswordByteLimitTests extends LoginContractSupport {
    @Autowired MockMvc mvc;
    @MockitoBean LoginService login;
    @MockitoBean JdbcClient jdbc;

    static Stream<Arguments> acceptedPasswords() {
        return Stream.of(Arguments.of("x", 1), Arguments.of("a".repeat(17), 17),
                Arguments.of(" padded ", 8), Arguments.of("ab\tcd", 5),
                Arguments.of("a".repeat(71), 71), Arguments.of("한".repeat(23) + "ab", 71),
                Arguments.of("a".repeat(72), 72), Arguments.of("한".repeat(24), 72),
                Arguments.of("😀".repeat(18), 72), Arguments.of("a".repeat(68) + "😀", 72));
    }

    @ParameterizedTest @MethodSource("acceptedPasswords")
    void passesNonblankInputUpTo72Utf8BytesUnchangedToAuthentication(String password, int bytes) throws Exception {
        // Given: valid input must reach credential verification, which returns the normal failure here.
        assertEquals(bytes, password.getBytes(StandardCharsets.UTF_8).length);
        when(login.login(any(LoginRequest.class))).thenThrow(new LoginService.LoginFailedException());
        // When / Then
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", "member@example.test", "password", password))))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.code").value("LOGIN_FAILED"));
        verify(login).login(new LoginRequest("member@example.test", password));
        verifyNoInteractions(jdbc);
    }

    static Stream<Arguments> oversizedPasswords() {
        return Stream.of(Arguments.of("a".repeat(73), 73), Arguments.of("한".repeat(24) + "a", 73),
                Arguments.of("😀".repeat(18) + "a", 73), Arguments.of("한".repeat(25), 75),
                Arguments.of("😀".repeat(19), 76), Arguments.of("a".repeat(1024), 1024));
    }

    @ParameterizedTest @MethodSource("oversizedPasswords")
    void rejectsOver72Utf8BytesWith400BeforeAnyLoginWork(String password, int bytes) throws Exception {
        // Given
        assertEquals(bytes, password.getBytes(StandardCharsets.UTF_8).length);
        // When / Then
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", "member@example.test", "password", password))))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data").doesNotExist()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("password")))
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        verifyNoInteractions(login, jdbc);
    }
}
