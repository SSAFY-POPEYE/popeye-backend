package com.popeye.backend.reservation;

import com.popeye.backend.reservation.QueueReservationClient.Claim;
import com.popeye.backend.reservation.ReservationService.Command;

interface ReservationQueue extends EntryAccessVerifier {
    Claim begin(Command command, String token);
    void committed(Command command, Claim claim, long reservationId);
    void failed(Command command, Claim claim);
}
