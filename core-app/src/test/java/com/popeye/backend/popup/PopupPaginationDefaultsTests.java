package com.popeye.backend.popup;

import java.util.List;

import com.popeye.backend.popup.controller.PopupListController;
import com.popeye.backend.popup.dto.PopupListResponse;
import com.popeye.backend.popup.dto.PopupListResponse.Data;
import com.popeye.backend.popup.service.PopupListService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
    private PopupListService popupList;

    // 페이지와 크기를 생략하면 설정에서 지정한 기본값을 사용한다.
    @Test
    void usesConfiguredDefaultsWhenPaginationParametersAreOmitted() throws Exception {
        given(popupList.findPage(2, 15)).willReturn(PopupListResponse.of(new Data(List.of(), 2, 15, 0, 0, false)));

        mvc.perform(get("/api/popups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.size").value(15));
    }

    // 요청에서 지정한 페이지와 크기가 설정 기본값보다 우선한다.
    @Test
    void requestParametersOverrideConfiguredDefaults() throws Exception {
        given(popupList.findPage(0, 5)).willReturn(PopupListResponse.of(new Data(List.of(), 0, 5, 0, 0, false)));

        mvc.perform(get("/api/popups").param("page", "0").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(5));
    }

    // 설정된 최대 크기와 같은 요청은 허용한다.
    @Test
    void acceptsTheConfiguredMaximumSize() throws Exception {
        given(popupList.findPage(0, 30)).willReturn(PopupListResponse.of(new Data(List.of(), 0, 30, 0, 0, false)));

        mvc.perform(get("/api/popups").param("page", "0").param("size", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(30));
    }

    // 설정된 최대 크기를 넘으면 팝업 조회 전에 400을 반환한다.
    @Test
    void rejectsSizeAboveTheConfiguredMaximumBeforeQueryingPopups() throws Exception {
        mvc.perform(get("/api/popups").param("page", "0").param("size", "31"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("size"))
                .andExpect(jsonPath("$.fieldErrors[0].reason").value("30 이하의 정수를 입력해 주세요."));

        verifyNoInteractions(popupList);
    }

    // 정수 범위를 넘는 파라미터는 서비스 호출 전에 해당 필드의 400으로 응답한다.
    @ParameterizedTest
    @ValueSource(strings = {"page", "size"})
    void rejectsValuesOutsideTheIntegerRangeBeforeQueryingPopups(String field) throws Exception {
        mvc.perform(get("/api/popups").param(field, "2147483648"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field));

        verifyNoInteractions(popupList);
    }
}
