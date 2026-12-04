-- What the examiner found wrong when accepting a report: the score (evidence and reviews are taken back) or only the
-- feedback (refund only). Reports accepted before the fault was recorded took everything back, so they are SCORE.
ALTER TABLE ai_result_reports ADD COLUMN fault VARCHAR(10) CHECK (fault IN ('SCORE', 'FEEDBACK'));
UPDATE ai_result_reports SET fault = 'SCORE' WHERE status = 'ACCEPTED';
ALTER TABLE ai_result_reports ADD CONSTRAINT chk_ai_result_reports_fault CHECK ((status = 'ACCEPTED') = (fault IS NOT NULL));
