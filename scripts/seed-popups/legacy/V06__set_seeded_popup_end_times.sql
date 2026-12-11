-- Legacy slots are TIMESTAMPs. Read them in UTC to compare with the new UTC DATETIME.
SET @seed06_previous_zone = @@session.time_zone;
SET SESSION time_zone = '+00:00';

UPDATE popups p
JOIN users u ON u.id = p.owner_id
LEFT JOIN (
    SELECT popup_id, MAX(ends_at) AS ends_at
    FROM popup_slots
    GROUP BY popup_id
) last_slot ON last_slot.popup_id = p.id
SET p.operation_ends_at = GREATEST(
    CASE
        -- The evening bookshop, sound exhibition, and listening session run until midnight on Fri/Sat.
        WHEN WEEKDAY(p.operation_end_date) IN (4, 5)
             AND u.email IN ('popeye-seed500-organizer-04@example.test',
                             'popeye-seed500-organizer-06@example.test',
                             'popeye-seed500-organizer-14@example.test')
            THEN TIMESTAMP(DATE_ADD(p.operation_end_date, INTERVAL 1 DAY))
        WHEN WEEKDAY(p.operation_end_date) IN (4, 5) THEN TIMESTAMP(p.operation_end_date, '20:00:00')
        WHEN WEEKDAY(p.operation_end_date) = 6 THEN TIMESTAMP(p.operation_end_date, '18:00:00')
        ELSE TIMESTAMP(p.operation_end_date, '19:00:00')
    END - INTERVAL 9 HOUR,
    COALESCE(last_slot.ends_at, CAST(p.operation_start_date AS DATETIME))
)
WHERE u.email REGEXP '^popeye-seed500-organizer-(0[1-9]|1[0-9]|2[0-5])@example[.]test$';

SET SESSION time_zone = @seed06_previous_zone;
