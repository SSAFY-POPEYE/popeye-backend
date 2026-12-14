-- A different submission key can resolve to the member's existing booking in the same popup.
CREATE TABLE reservation_request_aliases (
    user_id BIGINT NOT NULL,
    idempotency_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reservation_id BIGINT NOT NULL,
    requested_slot_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, idempotency_key),
    CONSTRAINT fk_reservation_request_aliases_reservation
        FOREIGN KEY (reservation_id) REFERENCES reservations (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
