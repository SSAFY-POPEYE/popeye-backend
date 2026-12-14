package com.popeye.backend.reservation.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

public record MyReservationListResponse(@Schema(example = "MY_RESERVATION_LIST") String code, Data data) {

    public static MyReservationListResponse of(Data data) {
        return new MyReservationListResponse("MY_RESERVATION_LIST", data);
    }

    @Schema(name = "MyReservationListData")
    public record Data(
            @Schema(description = "현재 페이지의 예약 목록. 각 항목은 API-13의 data와 같습니다.")
            List<ReservationSummary> items,
            @Schema(description = "요청한 페이지 번호", example = "0") int page,
            @Schema(description = "요청한 페이지 크기", example = "20") int size,
            @Schema(description = "본인의 전체 예약 수", example = "1") long totalElements,
            @Schema(description = "전체 페이지 수. 예약이 없으면 0", example = "1") long totalPages,
            @Schema(description = "다음 페이지 존재 여부", example = "false") boolean hasNext) {}
}
