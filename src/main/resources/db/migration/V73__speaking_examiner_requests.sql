-- A Speaking practice answer can be graded by the examiner the learner chose instead of by the AI. The submission keeps
-- how it is graded; one sent to an examiner waits in AWAITING_EXAMINER, which is not an "active" status: it does not block
-- the learner's next submission, exactly like a Writing essay waiting for its examiner.
ALTER TABLE speaking_submissions
    ADD COLUMN grading_mode VARCHAR(10) NOT NULL DEFAULT 'AI' CHECK (grading_mode IN ('AI', 'EXAMINER'));

ALTER TABLE speaking_submissions DROP CONSTRAINT chk_speaking_submissions_status;
ALTER TABLE speaking_submissions ADD CONSTRAINT chk_speaking_submissions_status CHECK (status IN (
    'UPLOADING', 'QUEUED', 'ANALYZING', 'GRADING', 'PAYMENT_PENDING', 'GRADED', 'FAILED_RETRYABLE', 'NEEDS_EXAMINER',
    'ABANDONED', 'AWAITING_EXAMINER'));

-- Only an examiner submission can wait for an examiner.
ALTER TABLE speaking_submissions ADD CONSTRAINT chk_speaking_submissions_examiner_mode
    CHECK (status <> 'AWAITING_EXAMINER' OR grading_mode = 'EXAMINER');

-- The review Assessment holds for a submission sent to an examiner. Kept apart from the Writing requests, which point at
-- essays. The first request of a submission is kept.
CREATE TABLE speaking_human_review_requests (
    submission_id UUID PRIMARY KEY REFERENCES speaking_submissions(id) ON DELETE CASCADE,
    user_id UUID NOT NULL,
    review_submission_id UUID NOT NULL UNIQUE,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_speaking_human_review_requests_user ON speaking_human_review_requests(user_id, requested_at DESC);
