ALTER TABLE queue_reservation_claims
    DROP INDEX ix_queue_claim_status,
    ADD INDEX ix_queue_claim_expiry (status, received_at, claim_id);
