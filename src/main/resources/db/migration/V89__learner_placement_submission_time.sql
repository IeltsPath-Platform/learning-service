-- When the attempt behind the estimate was handed in. Attempts are ordered by it, so that an older one graded late does
-- not replace a newer one. Null on estimates recorded before results carried it; those are ordered by completed_at.
ALTER TABLE learner_placements ADD COLUMN submitted_at TIMESTAMPTZ;
