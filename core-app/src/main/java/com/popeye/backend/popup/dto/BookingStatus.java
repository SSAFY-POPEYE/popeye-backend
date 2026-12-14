package com.popeye.backend.popup.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "예약 상태. UPCOMING은 예약 오픈 전, OPEN은 오픈 후 아직 시작하지 않은 "
        + "회차에 잔여석이 있는 상태, SOLD_OUT은 오픈 후 그런 회차에 잔여석이 없는 상태입니다.")
public enum BookingStatus {
    UPCOMING, OPEN, SOLD_OUT
}
