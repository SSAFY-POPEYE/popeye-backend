package com.popeye.backend.popup;

import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** API-16 / FN-12, Refs #55. Reuse test-only JWT keys and Clock, not API-15 business logic. */
abstract class HostPopupListContractSupport extends PopupCreateContractSupport {
    MockHttpServletRequestBuilder listRequest(long member) {
        return get("/api/host/popups").header("Authorization", "Bearer " + token(member));
    }

    ResultActions list(long member, int page, int size) throws Exception {
        return mvc.perform(listRequest(member).param("page", Integer.toString(page)).param("size", Integer.toString(size)));
    }
}
