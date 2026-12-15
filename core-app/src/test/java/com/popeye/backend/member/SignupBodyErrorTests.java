package com.popeye.backend.member;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(SignupController.class)
class SignupBodyErrorTests {
    @Autowired MockMvc mvc;
    @MockitoBean SignupService signupService;

    static Stream<Arguments> nonStringFields() {
        return Stream.of("email", "password", "name", "birthDate", "gender", "phone")
                .flatMap(field -> Stream.of(123, true, List.of("value"), Map.of("value", "x"))
                        .map(value -> Arguments.of(field, value)));
    }

    @ParameterizedTest(name = "non-string {0}: {index}") @MethodSource("nonStringFields")
    void identifiesFieldWhenItsJsonTypeCannotBeRead(String field, Object value) throws Exception {
        // Given
        String body = new JsonMapper().writeValueAsString(Map.of(field, value));
        // When / Then
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field))
                .andExpect(jsonPath("$.fieldErrors[0].reason").isNotEmpty());
        verifyNoInteractions(signupService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "[]", "null", ""})
    void returnsEmptyFieldErrorsWhenNoFieldCanBeIdentified(String body) throws Exception {
        // Given / When / Then
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
        verifyNoInteractions(signupService);
    }
}
