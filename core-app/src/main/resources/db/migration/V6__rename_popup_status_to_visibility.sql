ALTER TABLE popups
    DROP CHECK ck_popups_status,
    RENAME COLUMN status TO visibility,
    RENAME INDEX ix_popups_status_ends_at TO ix_popups_visibility_ends_at,
    ADD CONSTRAINT ck_popups_visibility CHECK (visibility IN ('ENABLED', 'DISABLED'));
