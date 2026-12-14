package com.popeye.backend.reservation;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Inserts reservation rows directly; API-12 owns the write path. */
final class ReservationFixtures {

    static final long OWNER_ID = 42000;
    static final long MEMBER_ID = 42001;
    static final long OTHER_MEMBER_ID = 42002;

    private final JdbcClient jdbc;

    ReservationFixtures(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insertMembers() {
        insertUser(OWNER_ID, "reservation-owner@example.test");
        insertUser(MEMBER_ID, "reservation-member@example.test");
        insertUser(OTHER_MEMBER_ID, "reservation-other@example.test");
    }

    void insertPopup(long popupId, String name, String visibility, Instant endsAt) {
        jdbc.sql("""
                INSERT INTO popups (id, owner_id, name, location, description, operation_start_date,
                                    operation_ends_at, booking_opens_at, max_companions, visibility)
                VALUES (?, ?, ?, '서울 성동구', '팝업 소개', '2030-06-01', ?, FROM_UNIXTIME(?), 1, ?)
                """).params(popupId, OWNER_ID, name, LocalDateTime.ofInstant(endsAt, ZoneOffset.UTC),
                Instant.parse("2030-05-31T05:00:00Z").getEpochSecond(), visibility).update();
    }

    void insertSlot(long slotId, long popupId, Instant startsAt, Instant endsAt) {
        jdbc.sql("""
                INSERT INTO popup_slots (id, popup_id, starts_at, ends_at, capacity, booked_count)
                VALUES (?, ?, FROM_UNIXTIME(?), FROM_UNIXTIME(?), 10, 1)
                """).params(slotId, popupId, startsAt.getEpochSecond(), endsAt.getEpochSecond()).update();
    }

    void insertReservation(long reservationId, long popupId, long slotId, long memberId, Instant createdAt) {
        jdbc.sql("""
                INSERT INTO reservations (id, reservation_number, popup_id, slot_id, user_id, queue_ticket_id,
                                          idempotency_key, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, FROM_UNIXTIME(?))
                """).params(reservationId, "PE-TEST-" + reservationId, popupId, slotId, memberId,
                "00000000-0000-0000-0000-0000000%05d".formatted(reservationId), "key-" + reservationId,
                createdAt.getEpochSecond()).update();
    }

    private void insertUser(long id, String email) {
        jdbc.sql("""
                INSERT INTO users (id, email, password_hash, name, birth_date, gender, phone)
                VALUES (?, ?, 'fixture', '회원', '2000-01-01', 'UNDISCLOSED', '01000000000')
                """).params(id, email).update();
    }
}
