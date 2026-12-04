-- The shared outbox relay leases a row with next_attempt_at and fails it for good with failed_at.
-- Until now the table was retried every second without limit; it is also purged like the other outboxes.
ALTER TABLE placement_speaking_outbox
    ADD COLUMN failed_at TIMESTAMPTZ,
    ADD COLUMN next_attempt_at TIMESTAMPTZ;

CREATE INDEX idx_placement_speaking_outbox_due ON placement_speaking_outbox (created_at, id)
    WHERE published_at IS NULL AND failed_at IS NULL;
