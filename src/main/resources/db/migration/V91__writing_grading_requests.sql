-- One row per essay sent to grading-service. The row holds the unit of the daily allowance the essay took, so it is given
-- back exactly once, whatever happens to the submission meanwhile.
CREATE TABLE writing_grading_requests (
    id UUID PRIMARY KEY,
    submission_id UUID NOT NULL REFERENCES lesson_writing_submissions (id) ON DELETE CASCADE,
    user_id UUID NOT NULL,
    quota_day DATE NOT NULL,
    sent_at TIMESTAMPTZ NOT NULL,
    last_sent_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    -- GRADED, or why there is no grade
    outcome VARCHAR(50)
);

CREATE INDEX idx_writing_grading_requests_open ON writing_grading_requests (sent_at) WHERE finished_at IS NULL;
CREATE INDEX idx_writing_grading_requests_submission ON writing_grading_requests (submission_id);
CREATE INDEX idx_writing_grading_requests_user ON writing_grading_requests (user_id);

-- The request whose answer the submission waits for; null while Learning grades the essay itself.
ALTER TABLE lesson_writing_submissions ADD COLUMN grading_request_id UUID;