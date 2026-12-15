package com.popeye.backend.popup;

import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** API-16 / FN-12, Refs #55, #70. Reuse test-only JWT keys and Clock, not API-15 business logic. */
abstract class HostPopupListContractSupport extends PopupCreateContractSupport {
    MockHttpServletRequestBuilder listRequest(long member) {
        return get("/api/host/popups").header("Authorization", "Bearer " + token(member));
    }

    ResultActions list(long member, int page, int size) throws Exception {
        return mvc.perform(listRequest(member).param("page", Integer.toString(page)).param("size", Integer.toString(size)))
                .andDo(HostPopupListContractSupport::assertHostResponse);
    }

    static void assertHostResponse(org.springframework.test.web.servlet.MvcResult result) throws Exception {
        var response = result.getResponse();
        String cache = response.getHeader("Cache-Control");
        org.junit.jupiter.api.Assertions.assertNotNull(cache);
        org.junit.jupiter.api.Assertions.assertTrue(java.util.Arrays.stream(cache.split(",")).map(String::strip)
                .anyMatch("no-store"::equalsIgnoreCase));
        org.junit.jupiter.api.Assertions.assertNull(response.getHeader("Set-Cookie"));
        org.junit.jupiter.api.Assertions.assertNull(result.getRequest().getSession(false));
        if (response.getStatus() == 503) return;
        org.junit.jupiter.api.Assertions.assertNotNull(response.getContentType());
        org.junit.jupiter.api.Assertions.assertTrue(org.springframework.http.MediaType.APPLICATION_JSON
                .isCompatibleWith(org.springframework.http.MediaType.parseMediaType(response.getContentType())));
        if (response.getStatus() >= 400) {
            var json = JSON.readTree(response.getContentAsString());
            org.junit.jupiter.api.Assertions.assertEquals(3, json.size());
            org.junit.jupiter.api.Assertions.assertTrue(json.path("code").isString());
            org.junit.jupiter.api.Assertions.assertFalse(json.path("message").asString().isBlank());
            org.junit.jupiter.api.Assertions.assertTrue(json.path("fieldErrors").isArray());
            if (response.getStatus() != 400) org.junit.jupiter.api.Assertions.assertTrue(json.path("fieldErrors").isEmpty());
            for (var error : json.path("fieldErrors")) {
                org.junit.jupiter.api.Assertions.assertEquals(2, error.size());
                org.junit.jupiter.api.Assertions.assertTrue(error.path("field").isString());
                org.junit.jupiter.api.Assertions.assertFalse(error.path("field").asString().isBlank());
                org.junit.jupiter.api.Assertions.assertTrue(error.path("reason").isString());
                org.junit.jupiter.api.Assertions.assertFalse(error.path("reason").asString().isBlank());
            }
        }
    }
}
