package com.popeye.backend.popup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.autoconfigure.exclude=" + PopupCreateContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false"})
@AutoConfigureMockMvc
class HostPopupListValidationTests extends HostPopupListContractSupport {
    @MockitoBean JdbcClient jdbc;

    @ParameterizedTest
    @CsvSource({"page,-1", "page,-2147483649", "page,2147483648", "page,9223372036854775807",
            "page,1.5", "page,abc", "size,0", "size,-1", "size,101", "size,2147483648", "size,1.5", "size,abc"})
    void invalidPaginationReturnsFieldErrorsWithoutDatabaseWork(String field, String value) throws Exception {
        // Given / When / Then
        mvc.perform(listRequest(42).param(field, value))
                .andDo(HostPopupListContractSupport::assertHostResponse).andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem(field)))
                .andExpect(result -> {
                    var json = JSON.readTree(result.getResponse().getContentAsString());
                    assertFalse(json.get("message").asString().isBlank());
                    for (var error : json.get("fieldErrors")) assertFalse(error.get("reason").asString().isBlank());
                });
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"absent", "invalid", "expired", "tampered", "Basic abc", "Bearer", "Bearer one,two"})
    void authenticationFailurePrecedesPaginationValidationAndDatabaseAccess(String kind) throws Exception {
        // Given
        var request = get("/api/host/popups").param("page", "invalid");
        if (!kind.equals("absent")) {
            String header = switch (kind) {
                case "expired" -> "Bearer " + token(42, NOW.minusSeconds(600));
                case "tampered" -> {
                    String value = token(42);
                    int index = value.lastIndexOf('.') + 1;
                    yield "Bearer " + value.substring(0, index) + (value.charAt(index) == 'A' ? 'B' : 'A')
                            + value.substring(index + 1);
                }
                case "invalid" -> "Bearer invalid";
                default -> kind;
            };
            request.header("Authorization", header);
        }
        // When / Then
        mvc.perform(request).andDo(HostPopupListContractSupport::assertHostResponse).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().doesNotExist("Location"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void duplicateAuthorizationHeadersDoNotSelectAnotherMember() throws Exception {
        // Given / When / Then
        mvc.perform(get("/api/host/popups").header("Authorization", "Bearer " + token(42), "Bearer " + token(43)))
                .andDo(HostPopupListContractSupport::assertHostResponse).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void cookieAndOwnerQueryCannotReplaceBearerAuthentication() throws Exception {
        // Given / When / Then
        mvc.perform(get("/api/host/popups").param("ownerId", "42")
                        .cookie(new jakarta.servlet.http.Cookie("accessToken", token(42))))
                .andDo(HostPopupListContractSupport::assertHostResponse).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verifyNoInteractions(jdbc);
    }

    @Test
    void transientDatabaseFailureReturnsEmpty503WithRetryAfterAndNoStore() throws Exception {
        // Given: fail at the common DB boundary, without assuming a new repository class name.
        when(jdbc.sql(anyString())).thenThrow(new TransientDataAccessResourceException("test DB failure"));
        // When / Then
        mvc.perform(listRequest(42)).andDo(HostPopupListContractSupport::assertHostResponse).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(""));
        verify(jdbc, atLeastOnce()).sql(anyString());
    }

    @ParameterizedTest @CsvSource({"-1,0", "-1,101", "invalid,invalid"})
    void independentInvalidPageAndSizeAreReturnedTogether(String page, String size) throws Exception {
        // Given / When / Then
        mvc.perform(listRequest(42).param("page", page).param("size", size))
                .andDo(HostPopupListContractSupport::assertHostResponse).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(org.hamcrest.Matchers.containsInAnyOrder("page", "size")));
        verifyNoInteractions(jdbc);
    }
}
