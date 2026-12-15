CREATE TABLE popup_create_requests (
    owner_id BIGINT NOT NULL,
    idempotency_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    popup_id BIGINT NOT NULL,
    PRIMARY KEY (owner_id, idempotency_key),
    CONSTRAINT fk_popup_create_requests_owner FOREIGN KEY (owner_id) REFERENCES users (id),
    CONSTRAINT fk_popup_create_requests_popup FOREIGN KEY (popup_id) REFERENCES popups (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
