package com.popeye.backend.popup.dto;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

import io.swagger.v3.oas.annotations.media.Schema;

public record PopupCreateResponse(@Schema(example = "POPUP_CREATED") String code, Data data) {

    public static PopupCreateResponse of(long popupId, OffsetDateTime createdAt) {
        return new PopupCreateResponse("POPUP_CREATED",
                new Data(Long.toString(popupId), createdAt.truncatedTo(ChronoUnit.SECONDS)));
    }

    @Schema(name = "PopupCreatedData")
    public record Data(@Schema(example = "501") String popupId,
                       @Schema(description = "DB 최초 생성 시각의 소수 초를 버린 초 단위 응답. 재전송에도 같은 값을 반환합니다.",
                               example = "2026-12-19T10:00:00+09:00")
                       OffsetDateTime createdAt) {}
}
