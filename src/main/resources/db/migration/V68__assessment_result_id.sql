-- The id of the result version applied for an attempt. Evidence of an Assessment item is identified by a hash that
-- includes it, so dropping the evidence of one essay needs it. Attempts applied before this column stay NULL.
ALTER TABLE assessment_result_versions ADD COLUMN result_id UUID;

-- Finding the essay of a learner by attempt item reads the learner's grading jobs.
CREATE INDEX idx_essay_grading_jobs_user ON essay_grading_jobs (user_id);
