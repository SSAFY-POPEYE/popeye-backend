package com.popeye.backend.popup;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = PopupListController.class, properties = {
        "popeye.popups.pagination.default-page=2",
        "popeye.popups.pagination.default-size=15",
        "popeye.popups.pagination.max-size=30"
})
class PopupPaginationDefaultsTests {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PopupListQuery popupList;

    // 페이지와 크기를 생략하면 설정에서 지정한 기본값을 사용한다.
    @Test
    void usesConfiguredDefaultsWhenPaginationParametersAreOmitted() throws Exception {
        given(popupList.findPage(2, 15)).willReturn(new PopupListQuery.PopupPage(List.of(), 2, 15, 0));

        mvc.perform(get("/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(15));
    }

    // 요청에서 지정한 페이지와 크기가 설정 기본값보다 우선한다.
    @Test
    void requestParametersOverrideConfiguredDefaults() throws Exception {
        given(popupList.findPage(0, 5)).willReturn(new PopupListQuery.PopupPage(List.of(), 0, 5, 0));

        mvc.perform(get("/popups").param("page", "0").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(5));
    }

    // 설정된 최대 크기와 같은 요청은 허용한다.
    @Test
    void acceptsTheConfiguredMaximumSize() throws Exception {
        given(popupList.findPage(0, 30)).willReturn(new PopupListQuery.PopupPage(List.of(), 0, 30, 0));

        mvc.perform(get("/popups").param("page", "0").param("size", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(30));
    }

    // 설정된 최대 크기를 넘으면 팝업 조회 전에 400을 반환한다.
    @Test
    void rejectsSizeAboveTheConfiguredMaximumBeforeQueryingPopups() throws Exception {
        mvc.perform(get("/popups").param("page", "0").param("size", "31"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("size"))
                .andExpect(jsonPath("$.fieldErrors[0].reason").value("30 이하의 정수를 입력해 주세요."));

        verifyNoInteractions(popupList);
    }
}
