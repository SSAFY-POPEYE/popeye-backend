package com.popeye.backend.popup.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;

import io.swagger.v3.oas.annotations.media.Schema;

public record PopupSummaryResponse(long popupId, String name, String place, LocalDate startDate,
                                   LocalDate endDate,
                                   @Schema(description = "예약 상태. SCHEDULED는 예약 오픈 전, OPEN은 오픈 후 아직 시작하지 않은 "
                                           + "회차에 잔여석이 있는 상태, SOLD_OUT은 오픈 후 그런 회차에 잔여석이 없는 상태입니다.",
                                           allowableValues = {"SCHEDULED", "OPEN", "SOLD_OUT"})
                                   String status, OffsetDateTime openAt) {}
