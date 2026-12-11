CREATE TABLE gamification_purchases (
    id UUID PRIMARY KEY,
    request_id UUID NOT NULL UNIQUE,
    user_id UUID NOT NULL,
    kind VARCHAR(24) NOT NULL CHECK (kind IN ('HEART_REFILL', 'STREAK_FREEZE')),
    point_cost INTEGER NOT NULL CHECK (point_cost >= 0),
    max_hearts INTEGER NOT NULL CHECK (max_hearts >= 0),
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'DECLINED')),
    unresolved_payments INTEGER NOT NULL DEFAULT 0 CHECK (unresolved_payments >= 0),
    result JSONB,
    failure_code VARCHAR(40),
    ledger_entry_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    completed_at TIMESTAMPTZ,
    CHECK ((status = 'COMPLETED') = (result IS NOT NULL)),
    CHECK ((status = 'DECLINED') = (failure_code IS NOT NULL))
);

CREATE UNIQUE INDEX uq_gamification_pending_purchase
    ON gamification_purchases (user_id, kind) WHERE status = 'PENDING';
