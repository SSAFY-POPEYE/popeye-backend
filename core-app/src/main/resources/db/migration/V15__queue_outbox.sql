-- A null member identifies a popup policy change. Replay reads authoritative rows,
-- never stale serialized policy. No FK: retain undelivered work across maintenance.
CREATE TABLE queue_outbox (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    popup_id BIGINT NOT NULL,
    member_id BIGINT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    delivered_at TIMESTAMP(6) NULL,
    INDEX ix_queue_delivery (delivered_at, id)
) ENGINE=InnoDB;
