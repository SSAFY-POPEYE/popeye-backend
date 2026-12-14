package com.popeye.backend.reservation.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record ReservationDetailResponse(@Schema(example = "RESERVATION_DETAIL") String code, ReservationSummary data) {

    public static ReservationDetailResponse of(ReservationSummary data) {
        return new ReservationDetailResponse("RESERVATION_DETAIL", data);
    }
}
