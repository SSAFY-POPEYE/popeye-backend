-- Local API-03 fixtures. Run after Flyway V5, in a scratch database.
-- Re-running keeps the original dates of existing fixtures and adds no duplicates.
SET @seed_previous_time_zone = @@session.time_zone;
SET SESSION time_zone = '+00:00';
SET @seed_today = DATE(UTC_TIMESTAMP() + INTERVAL 9 HOUR);

CREATE TEMPORARY TABLE api03_seed_popups AS
WITH RECURSIVE numbers AS (
    SELECT 1 AS n
    UNION ALL
    SELECT n + 1 FROM numbers WHERE n < 48
)
SELECT n,
       CONCAT('[API-03] 팝업 ', LPAD(n, 2, '0')) AS popup_name,
       CASE
           WHEN n > 45 THEN 'ENDED'
           WHEN n > 30 THEN 'SCHEDULED'
           WHEN MOD(n, 2) = 0 THEN 'SOLD_OUT'
           ELSE 'OPEN'
       END AS fixture_status,
       CASE
           WHEN n > 45 THEN -20
           WHEN n > 30 THEN 1 + ((n - 31) DIV 3)
           ELSE -10 + ((n - 1) DIV 3)
       END AS opening_day
FROM numbers;

START TRANSACTION;

INSERT INTO users (email, password_hash, name, birth_date, gender, phone)
VALUES
    ('api03-seed-owner@example.test', 'seed-login-disabled', '테스트 운영자', '1990-01-01', 'UNDISCLOSED', '01000000000'),
    ('api03-seed-guest-1@example.test', 'seed-login-disabled', '테스트 방문자 1', '1990-01-01', 'UNDISCLOSED', '01000000001'),
    ('api03-seed-guest-2@example.test', 'seed-login-disabled', '테스트 방문자 2', '1990-01-01', 'UNDISCLOSED', '01000000002')
ON DUPLICATE KEY UPDATE id = users.id;

SELECT id INTO @seed_owner FROM users WHERE email = 'api03-seed-owner@example.test';

-- Groups of three share an opening time, including across page boundaries 20/21 and 40/41.
INSERT INTO popups (owner_id, name, location, description, operation_start_date,
                    operation_ends_at, booking_opens_at, max_companions)
SELECT @seed_owner, fixture.popup_name, '서울 성동구', 'API-03 로컬 테스트 데이터',
       IF(fixture.fixture_status = 'ENDED', @seed_today - INTERVAL 10 DAY, @seed_today + INTERVAL 7 DAY),
       TIMESTAMP(
           IF(fixture.fixture_status = 'ENDED', @seed_today - INTERVAL 1 DAY, @seed_today + INTERVAL 15 DAY)
       ) - INTERVAL 9 HOUR,
       TIMESTAMP(DATE_ADD(@seed_today, INTERVAL fixture.opening_day DAY), '01:00:00'), 2
FROM api03_seed_popups fixture
WHERE NOT EXISTS (
    SELECT 1 FROM popups p WHERE p.owner_id = @seed_owner AND p.name = fixture.popup_name
)
ORDER BY fixture.n;

CREATE TEMPORARY TABLE api03_seed_slots AS
SELECT p.id AS popup_id, fixture.n, fixture.fixture_status, slots.slot_number,
       TIMESTAMP(p.operation_start_date, slots.start_time) AS starts_at
FROM api03_seed_popups fixture
JOIN popups p ON p.owner_id = @seed_owner AND p.name = fixture.popup_name
CROSS JOIN (
    SELECT 1 AS slot_number, '01:00:00' AS start_time
    UNION ALL
    SELECT 2, '05:00:00'
) slots;

INSERT INTO popup_slots (popup_id, starts_at, ends_at, capacity, booked_count)
SELECT fixture.popup_id, fixture.starts_at, fixture.starts_at + INTERVAL 1 HOUR, 1, 0
FROM api03_seed_slots fixture
WHERE NOT EXISTS (
    SELECT 1 FROM popup_slots s WHERE s.popup_id = fixture.popup_id AND s.starts_at = fixture.starts_at
);

-- Sold-out popups have two actual reservations. Open popups have one full slot and one free slot.
INSERT INTO reservations (reservation_number, popup_id, slot_id, user_id, queue_ticket_id, idempotency_key)
SELECT CONCAT('API03-', LPAD(fixture.n, 2, '0'), '-', fixture.slot_number), s.popup_id, s.id, guest.id,
       CONCAT('a0300000-0000-4000-8000-', LPAD(fixture.n * 10 + fixture.slot_number, 12, '0')),
       CONCAT('a0300000-0000-4000-8000-', LPAD(fixture.n * 10 + fixture.slot_number, 12, '0'))
FROM api03_seed_slots fixture
JOIN popup_slots s ON s.popup_id = fixture.popup_id AND s.starts_at = fixture.starts_at
JOIN users guest ON guest.email = CONCAT('api03-seed-guest-', fixture.slot_number, '@example.test')
WHERE (fixture.fixture_status = 'SOLD_OUT' OR (fixture.fixture_status = 'OPEN' AND fixture.slot_number = 1))
  AND NOT EXISTS (
      SELECT 1 FROM reservations r WHERE r.popup_id = s.popup_id AND r.user_id = guest.id
  )
  AND NOT EXISTS (
      SELECT 1 FROM reservations r WHERE r.slot_id = s.id
  );

UPDATE popup_slots s
JOIN api03_seed_slots fixture ON fixture.popup_id = s.popup_id AND fixture.starts_at = s.starts_at
SET s.booked_count = (SELECT COUNT(*) FROM reservations r WHERE r.slot_id = s.id);

COMMIT;

DROP TEMPORARY TABLE api03_seed_slots;
DROP TEMPORARY TABLE api03_seed_popups;
SET SESSION time_zone = @seed_previous_time_zone;
