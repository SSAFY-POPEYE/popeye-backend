package com.popeye.backend.reservation;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

record MemberReservationListResponse(@Schema(example = MemberReservationListResponse.CODE) String code, Data data) {

    static final String CODE = "MY_RESERVATION_LIST";

    @Schema(name = "MemberReservationListData")
    record Data(List<ReservationSummary> items, int page, int size,
                long totalElements, long totalPages, boolean hasNext) {}
}
