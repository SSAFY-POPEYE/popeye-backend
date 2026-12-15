package com.popeye.backend.popup.dto;

import com.popeye.backend.popup.dto.PopupListResponse.Data;
import io.swagger.v3.oas.annotations.media.Schema;

public record HostPopupListResponse(@Schema(example = "HOST_POPUP_LIST") String code, Data data) {

    public static HostPopupListResponse of(Data data) {
        return new HostPopupListResponse("HOST_POPUP_LIST", data);
    }
}
