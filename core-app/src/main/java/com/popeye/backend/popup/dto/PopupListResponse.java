package com.popeye.backend.popup.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

public record PopupListResponse(@Schema(example = "POPUP_LIST") String code, Data data) {

    public static PopupListResponse of(Data data) {
        return new PopupListResponse("POPUP_LIST", data);
    }

    @Schema(name = "PopupListData")
    public record Data(
            @Schema(description = "현재 페이지의 팝업 목록") List<Item> items,
            @Schema(description = "요청한 페이지 번호", example = "0") int page,
            @Schema(description = "요청한 페이지 크기", example = "20") int size,
            @Schema(description = "조회 대상의 전체 팝업 수", example = "453") long totalElements,
            @Schema(description = "조회 대상의 전체 페이지 수. 조회 대상이 없으면 0", example = "23") long totalPages,
            @Schema(description = "다음 페이지 존재 여부", example = "true") boolean hasNext) {}

    @Schema(name = "PopupListItem")
    public record Item(String popupId, String name, String location,
                       LocalDate operationStartDate, LocalDate operationEndDate,
                       OffsetDateTime bookingOpensAt, BookingStatus status) {}
}
