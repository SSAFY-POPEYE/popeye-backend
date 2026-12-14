package com.popeye.backend.reservation;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Verifies the issued entry token for this member and popup without changing the reservation timer. */
public interface EntryAccessVerifier {

    Result verify(long memberId, long popupId, String entryToken, Instant observedAt);

    sealed interface Result permits Granted, Rejection {}

    /** The reservation deadline is absent until the reservation timer starts. */
    record Granted(UUID ticketId, Optional<Instant> reservationExpiresAt) implements Result {
        public Granted {
            Objects.requireNonNull(ticketId);
            Objects.requireNonNull(reservationExpiresAt);
        }
    }

    enum Rejection implements Result { NOT_ENTERED, ENTRY_EXPIRED }
}
