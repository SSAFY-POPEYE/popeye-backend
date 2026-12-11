-- Store end instants as UTC DATETIME values. Legacy date-only writes default to midnight
-- after the last operating day in Seoul, including the original development seed batches.
ALTER TABLE popups
    ADD COLUMN status VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ENABLED',
    ADD COLUMN operation_ends_at DATETIME(6) NOT NULL
        DEFAULT (TIMESTAMP(DATE_ADD(operation_end_date, INTERVAL 1 DAY)) - INTERVAL 9 HOUR),
    ADD CONSTRAINT ck_popups_status CHECK (status IN ('ENABLED', 'DISABLED')),
    ADD INDEX ix_popups_status_ends_at (status, operation_ends_at);
