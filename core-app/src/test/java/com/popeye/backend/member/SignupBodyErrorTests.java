package com.popeye.backend.member;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

    @ParameterizedTest
    @ValueSource(strings = {"email", "password", "name", "birthDate", "gender", "phone"})
    void identifiesFieldWhenItsJsonTypeCannotBeRead(String field) throws Exception {
        // Given
        String body = "{\"" + field + "\":{}}";
        // When / Then
        mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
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
        mvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
        verifyNoInteractions(signupService);
    }
}
