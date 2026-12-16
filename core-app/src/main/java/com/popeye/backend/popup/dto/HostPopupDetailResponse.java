package com.popeye.backend.popup.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import com.popeye.backend.popup.dto.HostPopupListResponse.Status;
import io.swagger.v3.oas.annotations.media.Schema;

public record HostPopupDetailResponse(@Schema(example = "HOST_POPUP_DETAIL") String code, Detail data) {

    @Schema(name = "HostPopupDetailData")
    public record Detail(String popupId, String name, String location, String description,
                         LocalDate operationStartDate, LocalDate operationEndDate, OffsetDateTime bookingOpensAt,
                         int maxCompanions, Status status, List<TimeSlot> timeSlots,
                         @Schema(description = "최초 등록 시각. API-15·16과 동일하게 소수 초를 버린 서울 시각",
                                 example = "2026-12-19T10:00:00+09:00") OffsetDateTime createdAt) {}

    @Schema(name = "HostPopupDetailTimeSlot")
    public record TimeSlot(String slotId, OffsetDateTime startsAt, OffsetDateTime endsAt,
                           @Schema(description = "등록 정원. 예약 건수 기준이며 잔여 정원이 아닙니다.", example = "20")
                           int capacity) {}
}
