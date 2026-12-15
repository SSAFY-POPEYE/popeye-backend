package com.popeye.backend.popup;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"management.health.redis.enabled=false",
        "popeye.popups.pagination.default-page=1", "popeye.popups.pagination.default-size=2",
        "popeye.popups.pagination.max-size=3"})
@AutoConfigureMockMvc
@Transactional
class HostPopupListPaginationDefaultsTests extends HostPopupListDatabaseSupport {
    @Test
    void sharedPaginationSettingsControlOmittedParameters() throws Exception {
        // Given
        for (int i=0; i<5; i++) popup(owner);
        // When
        var response = mvc.perform(listRequest(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("HOST_POPUP_LIST")).andReturn();
        var result = JSON.readTree(response.getResponse().getContentAsString()).get("data");
        // Then
        page(result, 1, 2, 5, 3, true);
        assertEquals(2, ids(result).size());
    }

    @Test
    void explicitParametersOverrideDefaultsAndConfiguredMaximumIsAccepted() throws Exception {
        // Given
        for (int i=0; i<5; i++) popup(owner);
        // When / Then
        var result = data(owner, 0, 3);
        page(result, 0, 3, 5, 2, true);
        assertEquals(3, ids(result).size());
    }

    @Test
    void configuredMaximumIsEnforcedInsteadOfHardcoded100() throws Exception {
        // Given / When / Then
        list(owner, 0, 4).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("size"));
    }
}
