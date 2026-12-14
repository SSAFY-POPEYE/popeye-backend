-- Run against a disposable development database after signing up the fixture member.
SET time_zone = '+00:00';
START TRANSACTION;

SET @query_fixture_member_id = (
    SELECT id FROM users WHERE email = 'reservation-owner@example.test'
);

INSERT INTO popups (owner_id, name, location, description, operation_start_date,
                    operation_ends_at, booking_opens_at, max_companions, visibility)
VALUES (@query_fixture_member_id, 'POP-EYE 체험 팝업', '서울 성동구', '예약 조회 검증용 팝업',
        '2030-06-01', '2030-06-03 15:00:00', '2030-05-31 05:00:00', 1, 'DISABLED');
SET @query_fixture_popup_id = LAST_INSERT_ID();

INSERT INTO popup_slots (popup_id, starts_at, ends_at, capacity, booked_count)
VALUES (@query_fixture_popup_id, '2030-06-02 04:00:00', '2030-06-02 05:00:00', 10, 1);
SET @query_fixture_slot_id = LAST_INSERT_ID();

INSERT INTO reservations (reservation_number, popup_id, slot_id, user_id,
                          queue_ticket_id, idempotency_key, created_at)
VALUES (CONCAT('PE-TEST-', LEFT(REPLACE(UUID(), '-', ''), 24)),
        @query_fixture_popup_id, @query_fixture_slot_id, @query_fixture_member_id,
        UUID(), UUID(), '2030-06-01 05:00:40');

COMMIT;
SELECT LAST_INSERT_ID() AS reservationId;
