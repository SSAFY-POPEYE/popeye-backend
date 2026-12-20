ALTER TABLE admin_reports
    ADD COLUMN metrics_json JSON NULL,
    ADD COLUMN ai_json JSON NULL,
    ADD COLUMN evidence_mismatch_count INT UNSIGNED NOT NULL DEFAULT 0,
    ADD COLUMN analysis_ready_at DATETIME(6) NULL,
    ADD COLUMN analysis_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN analysis_lease_until DATETIME(6) NULL,
    ADD INDEX ix_admin_reports_analysis (ai_status, analysis_ready_at, id),
    ADD INDEX ix_admin_reports_analysis_lease (ai_status, analysis_lease_until);

CREATE TABLE admin_report_requests (
    admin_id BIGINT NOT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    range_start DATETIME(6) NOT NULL,
    range_end DATETIME(6) NOT NULL,
    memo TEXT NOT NULL,
    claim_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    claim_until DATETIME(6) NULL,
    expires_at DATETIME(6) NOT NULL,
    report_id BIGINT NULL,
    PRIMARY KEY (admin_id, request_key),
    INDEX ix_admin_report_requests_expiry (expires_at),
    CONSTRAINT fk_admin_report_requests_admin FOREIGN KEY (admin_id) REFERENCES users (id),
    CONSTRAINT fk_admin_report_requests_report FOREIGN KEY (report_id) REFERENCES admin_reports (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
