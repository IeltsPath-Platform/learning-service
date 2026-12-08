-- A learner's request to start a mock exam, written before any point is taken so a crash or a timeout between paying
-- and opening the exam can be settled by repeating the request. PENDING: not settled yet; STARTED: the exam is open;
-- CANCELLED: nothing was charged, or the charge was given back.
CREATE TABLE mock_exam_starts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    package_version_id UUID NOT NULL,
    point_cost INTEGER NOT NULL CHECK (point_cost >= 0),
    request_id UUID NOT NULL UNIQUE,
    status VARCHAR(12) NOT NULL CHECK (status IN ('PENDING', 'STARTED', 'CANCELLED')),
    ledger_entry_id UUID,
    attempt_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    settled_at TIMESTAMPTZ
);

CREATE INDEX mock_exam_starts_pending_by_user ON mock_exam_starts (user_id, created_at) WHERE status = 'PENDING';