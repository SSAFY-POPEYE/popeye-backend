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
    public record Data(List<Item> items, int page, int size, long totalElements, long totalPages, boolean hasNext) {}

    @Schema(name = "HostPopupListItem")
    public record Item(String popupId, String name, String location,
                       LocalDate operationStartDate, LocalDate operationEndDate,
                       OffsetDateTime bookingOpensAt, Status status, Visibility visibility) {}

    @Schema(name = "HostPopupStatus", description = "운영 종료 여부를 우선 판정하며 공개 여부와 독립적입니다.")
    public enum Status { ENDED, UPCOMING, OPEN, SOLD_OUT }

    @Schema(name = "HostPopupVisibility")
    public enum Visibility { ENABLED, DISABLED }
}
