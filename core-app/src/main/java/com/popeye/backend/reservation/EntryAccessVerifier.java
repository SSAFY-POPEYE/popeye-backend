package com.popeye.backend.reservation;

import java.time.Instant;

/** Verifies the issued entry token for this member and popup without changing the reservation timer. */
public interface EntryAccessVerifier {

    Status verify(long memberId, long popupId, String entryToken, Instant observedAt);

    enum Status { ALLOWED, NOT_ENTERED, ENTRY_EXPIRED }
}
