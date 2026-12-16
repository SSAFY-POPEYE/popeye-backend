-- A rolled-back request may retry with the same key. Keep each claim's terminal state
-- so a delayed failure signal cannot clear a newer claim on the same entry.
ALTER TABLE queue_reservation_claims DROP INDEX uq_queue_claim_request;
