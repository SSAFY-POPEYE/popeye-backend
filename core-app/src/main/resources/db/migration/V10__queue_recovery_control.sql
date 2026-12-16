-- Queue state remains in nonpersistent Redis. Only fencing and unresolved reservation claims are durable.
CREATE TABLE queue_control (
    id TINYINT PRIMARY KEY,
    generation CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    running BOOLEAN NOT NULL DEFAULT FALSE,
    CONSTRAINT ck_queue_control_singleton CHECK (id = 1)
) ENGINE=InnoDB;

INSERT INTO queue_control(id, generation, running) VALUES (1, UUID(), FALSE);

CREATE TABLE queue_reservation_claims (
    claim_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    generation CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_id BIGINT NOT NULL,
    popup_id BIGINT NOT NULL,
    ticket_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    entry_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    received_at DATETIME(6) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    CONSTRAINT uq_queue_claim_request UNIQUE(member_id, request_key),
    CONSTRAINT ck_queue_claim_status CHECK(status IN ('PENDING', 'COMMITTED', 'FAILED')),
    INDEX ix_queue_claim_status(status)
) ENGINE=InnoDB;
