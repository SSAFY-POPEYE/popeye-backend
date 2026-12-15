package com.popeye.backend.popup.dto;

import java.time.OffsetDateTime;

import io.swagger.v3.oas.annotations.media.Schema;

public record PopupCreateResponse(@Schema(example = "POPUP_CREATED") String code, Data data) {

    public static PopupCreateResponse of(long popupId, OffsetDateTime createdAt) {
        return new PopupCreateResponse("POPUP_CREATED", new Data(Long.toString(popupId), createdAt));
    }

    @Schema(name = "PopupCreatedData")
    public record Data(@Schema(example = "501") String popupId,
                       @Schema(description = "DB에 저장된 최초 생성 시각. 재전송에도 같은 값을 반환합니다.")
                       OffsetDateTime createdAt) {}
}
