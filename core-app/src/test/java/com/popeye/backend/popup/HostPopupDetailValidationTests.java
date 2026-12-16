package com.popeye.backend.popup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.hamcrest.Matchers.hasItem;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** API-17 / FN-12, Refs #72. Validate at the real HTTP boundary without a database. */
@SpringBootTest(properties = {"spring.autoconfigure.exclude=" + PopupCreateContractSupport.EXCLUDE_DB,
        "management.health.redis.enabled=false"})
@AutoConfigureMockMvc
class HostPopupDetailValidationTests extends HostPopupListContractSupport {
    @MockitoBean JdbcClient jdbc;

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.0", "1e2", "+1", "abc", " 1", "9223372036854775808", "１２"})
    void malformedOrOutOfRangePopupIdReturns400BeforeDatabaseAccess(String popupId) throws Exception {
        // Given / When / Then
        mvc.perform(get("/api/host/popups/{popupId}", popupId).header("Authorization", "Bearer " + token(42)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].field").value(hasItem("popupId")))
                .andDo(HostPopupListContractSupport::assertHostResponse);
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest @ValueSource(strings = {"absent", "invalid", "expired", "tampered", "Basic abc", "Bearer", "Bearer one,two"})
    void authenticationFailurePrecedesInvalidIdParsingAndDatabaseLookup(String kind) throws Exception {
        // Given
        var request = get("/api/host/popups/not-a-number");
        if (!kind.equals("absent")) {
            String header = switch (kind) {
                case "expired" -> "Bearer " + token(42, NOW.minusSeconds(600));
                case "invalid" -> "Bearer invalid";
                case "tampered" -> {
                    String value = token(42);
                    int index = value.lastIndexOf('.') + 1;
                    yield "Bearer " + value.substring(0, index) + (value.charAt(index) == 'A' ? 'B' : 'A') + value.substring(index + 1);
                }
                default -> kind;
            };
            request.header("Authorization", header);
        }
        // When / Then
        mvc.perform(request).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().doesNotExist("Location"))
                .andDo(HostPopupListContractSupport::assertHostResponse);
        verifyNoInteractions(jdbc);
    }

    @Test
    void duplicateAuthorizationHeadersDoNotChooseASubmittedOwner() throws Exception {
        // Given / When / Then
        mvc.perform(get("/api/host/popups/1").header("Authorization", "Bearer " + token(42), "Bearer " + token(43)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andDo(HostPopupListContractSupport::assertHostResponse);
        verifyNoInteractions(jdbc);
    }

    @Test
    void cookieAndOwnerQueryCannotReplaceBearerAuthentication() throws Exception {
        // Given / When / Then
        mvc.perform(get("/api/host/popups/1").param("ownerId", "42")
                        .cookie(new jakarta.servlet.http.Cookie("accessToken", token(42))))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andDo(HostPopupListContractSupport::assertHostResponse);
        verifyNoInteractions(jdbc);
    }
}
