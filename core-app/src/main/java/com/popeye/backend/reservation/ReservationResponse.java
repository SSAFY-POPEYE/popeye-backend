package com.popeye.backend.reservation;

import java.time.OffsetDateTime;

record ReservationResponse(String code, Data data) {

    record Data(String reservationId, String reservationNumber, String popupId, String slotId,
                OffsetDateTime createdAt) {}
}
