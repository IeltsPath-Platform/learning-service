-- Essays are graded by a background job: a claim with a lease, so a job that dies is picked up again, and a count of
-- claims, so an essay that keeps failing is given up instead of retried for ever.
ALTER TABLE lesson_writing_submissions ADD COLUMN claimed_at TIMESTAMPTZ;
ALTER TABLE lesson_writing_submissions ADD COLUMN grading_attempts INTEGER NOT NULL DEFAULT 0;
CREATE INDEX idx_lesson_writing_grading_queue ON lesson_writing_submissions (grading_started_at) WHERE status = 'GRADING';
