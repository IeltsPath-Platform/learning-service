-- When an examiner should have answered a report: its creation time plus learning.ai-result-report.response-hours at
-- the time it was sent, kept so a later change of the setting does not move a deadline the learner was already shown.
-- Reports sent before this column existed get the default of 72 hours.
ALTER TABLE ai_result_reports ADD COLUMN due_at TIMESTAMPTZ;
UPDATE ai_result_reports SET due_at = created_at + INTERVAL '72 hours';
ALTER TABLE ai_result_reports ALTER COLUMN due_at SET NOT NULL;
ALTER TABLE ai_result_reports ADD CONSTRAINT chk_ai_result_reports_due_after_created CHECK (due_at > created_at);
