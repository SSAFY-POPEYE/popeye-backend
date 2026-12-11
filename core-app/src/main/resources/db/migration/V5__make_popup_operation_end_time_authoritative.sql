-- operation_start_date is a Seoul calendar date; operation_ends_at is a UTC DATETIME.
ALTER TABLE popups
    ALTER COLUMN operation_ends_at DROP DEFAULT,
    DROP CHECK ck_popups_operation_dates,
    DROP COLUMN operation_end_date,
    ADD CONSTRAINT ck_popups_operation_window
        CHECK (operation_ends_at > TIMESTAMP(operation_start_date) - INTERVAL 9 HOUR);
