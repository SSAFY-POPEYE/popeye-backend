package com.popeye.backend.reservation.dto;

import java.time.OffsetDateTime;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "Reservation", description = "회원 본인의 확정 예약")
public record ReservationSummary(
        @Schema(description = "예약 ID", example = "10001") String reservationId,
        @Schema(description = "예약 번호", example = "PE-EXAMPLE-10001") String reservationNumber,
        Popup popup,
        TimeSlot timeSlot,
        @Schema(description = "예약 확정 시각", example = "2026-12-20T14:00:40+09:00") OffsetDateTime createdAt) {

    @Schema(name = "ReservationPopup")
    public record Popup(
            @Schema(example = "501") String popupId,
            @Schema(example = "POP-EYE 체험 팝업") String name,
            @Schema(example = "서울 성동구") String location,
            @Schema(description = "함께 입장할 수 있는 최대 동반 인원", example = "1") int maxCompanions) {}

    @Schema(name = "ReservationTimeSlot", description = "방문 회차. 방문 날짜는 startsAt의 한국 날짜입니다.")
    public record TimeSlot(
            @Schema(example = "701") String slotId,
            @Schema(example = "2026-12-21T13:00:00+09:00") OffsetDateTime startsAt,
            @Schema(example = "2026-12-21T14:00:00+09:00") OffsetDateTime endsAt) {}
}
