-- Report timestamps are UTC. API responses render them with the Seoul offset.
CREATE TABLE admin_reports (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    memo TEXT NULL,
    range_start DATETIME(6) NOT NULL,
    range_end DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    ai_status VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    CONSTRAINT ck_admin_reports_range CHECK (range_start < range_end),
    CONSTRAINT ck_admin_reports_ai_status CHECK (ai_status IN ('ANALYZING', 'COMPLETED', 'FAILED')),
    INDEX ix_admin_reports_created_at_id (created_at DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
