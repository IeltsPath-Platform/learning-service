-- The essay grading queue now serves every Assessment test, not only the placement test.
ALTER TABLE placement_writing_jobs RENAME TO essay_grading_jobs;
ALTER INDEX idx_placement_writing_jobs_claim RENAME TO idx_essay_grading_jobs_claim;
