-- One row per Speaking submission sent to grading-service; a submission without a row is graded by Learning itself. The
-- row holds the unit of the daily allowance the submission took, so it is given back exactly once.
CREATE TABLE speaking_grading_requests (
    id UUID PRIMARY KEY,
    submission_id UUID NOT NULL UNIQUE REFERENCES speaking_submissions (id) ON DELETE CASCADE,
    user_id UUID NOT NULL,
    quota_day DATE NOT NULL,
    sent_at TIMESTAMPTZ NOT NULL,
    last_sent_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    -- GRADED, or why there is no grade
    outcome VARCHAR(50)
);

CREATE INDEX idx_speaking_grading_requests_open ON speaking_grading_requests (sent_at) WHERE finished_at IS NULL;
CREATE INDEX idx_speaking_grading_requests_user ON speaking_grading_requests (user_id);
