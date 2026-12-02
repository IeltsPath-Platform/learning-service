-- A learner can also report the AI grading of the Speaking part of a placement test; the subject id is the placement
-- attempt id, the key of placement_speaking_jobs.
ALTER TABLE ai_result_reports DROP CONSTRAINT IF EXISTS ai_result_reports_subject_type_check;
ALTER TABLE ai_result_reports ADD CONSTRAINT ai_result_reports_subject_type_check
    CHECK (subject_type IN ('WRITING_SUBMISSION', 'SPEAKING_SUBMISSION', 'ASSESSMENT_ESSAY', 'PLACEMENT_SPEAKING'));
