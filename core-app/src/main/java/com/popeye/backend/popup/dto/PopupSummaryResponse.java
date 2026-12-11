package com.popeye.backend.popup.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record PopupSummaryResponse(long popupId, String name, String place, LocalDate startDate,
                                   LocalDate endDate, String status, OffsetDateTime openAt) {}
