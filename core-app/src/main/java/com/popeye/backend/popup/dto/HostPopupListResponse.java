package com.popeye.backend.popup.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

public record HostPopupListResponse(@Schema(example = "HOST_POPUP_LIST") String code, Data data) {

    public static HostPopupListResponse of(Data data) {
        return new HostPopupListResponse("HOST_POPUP_LIST", data);
    }

    @Schema(name = "HostPopupListData")
    public record Data(
            @Schema(description = "현재 페이지의 본인 등록 팝업 목록") List<Item> items,
            @Schema(description = "요청한 페이지 번호", example = "0") int page,
            @Schema(description = "요청한 페이지 크기", example = "20") int size,
            @Schema(description = "본인이 등록한 전체 팝업 수", example = "1") long totalElements,
            @Schema(description = "전체 페이지 수. 조회 대상이 없으면 0", example = "1") long totalPages,
            @Schema(description = "다음 페이지 존재 여부", example = "false") boolean hasNext) {}

    @Schema(name = "HostPopupListItem")
    public record Item(String popupId, String name, String location,
                       LocalDate operationStartDate, LocalDate operationEndDate,
                       OffsetDateTime bookingOpensAt, Status status,
                       @Schema(description = "최초 등록 시각. API-15와 동일하게 소수 초를 버린 서울 시각",
                               example = "2026-12-19T10:00:00+09:00") OffsetDateTime createdAt) {}

    @Schema(name = "HostPopupStatus", description = "관리 상태. 운영 종료 시각 이상이면 ENDED가 우선하며, "
            + "그 전에는 예약 오픈 전 UPCOMING, 오픈 후 예약 가능한 미래 시간대의 잔여 정원에 따라 OPEN 또는 SOLD_OUT")
    public enum Status {
        UPCOMING, OPEN, SOLD_OUT, ENDED
    }
}
