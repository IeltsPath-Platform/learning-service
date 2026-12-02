-- A learner's report of an AI grading result (Writing, Speaking, or an essay Learning graded for an Assessment test).
-- One report per result, ever. point_cost and debit_ledger_entry_id are what the grading charged, kept with the report so
-- the refund stays known when the graded submission is deleted by retention before an examiner resolves the report.
CREATE TABLE ai_result_reports (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    subject_type VARCHAR(30) NOT NULL
        CHECK (subject_type IN ('WRITING_SUBMISSION', 'SPEAKING_SUBMISSION', 'ASSESSMENT_ESSAY')),
    subject_id UUID NOT NULL,
    reason VARCHAR(20) NOT NULL CHECK (reason IN ('OFFENSIVE', 'WRONG_SCORE', 'WRONG_FEEDBACK', 'OTHER')),
    note TEXT CHECK (note IS NULL OR length(btrim(note)) BETWEEN 1 AND 1000),
    status VARCHAR(12) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'ACCEPTED', 'DISMISSED')),
    resolution_note TEXT CHECK (resolution_note IS NULL OR length(btrim(resolution_note)) BETWEEN 1 AND 1000),
    resolved_by UUID,
    resolved_at TIMESTAMPTZ,
    point_cost INTEGER NOT NULL DEFAULT 0 CHECK (point_cost >= 0),
    debit_ledger_entry_id UUID,
    refunded_points INTEGER NOT NULL DEFAULT 0 CHECK (refunded_points >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_ai_result_reports_subject UNIQUE (subject_type, subject_id),
    CONSTRAINT chk_ai_result_reports_other_note CHECK (reason <> 'OTHER' OR note IS NOT NULL),
    CONSTRAINT chk_ai_result_reports_resolution CHECK (
        (status = 'PENDING' AND resolved_by IS NULL AND resolved_at IS NULL AND resolution_note IS NULL
            AND refunded_points = 0)
        OR (status <> 'PENDING' AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL
            AND resolution_note IS NOT NULL)),
    CONSTRAINT chk_ai_result_reports_refund CHECK (status = 'ACCEPTED' OR refunded_points = 0)
);
CREATE INDEX idx_ai_result_reports_user ON ai_result_reports (user_id);

-- A new report is work for the Examiner queue.
ALTER TABLE work_items DROP CONSTRAINT work_items_kind_check;
ALTER TABLE work_items ADD CONSTRAINT work_items_kind_check CHECK (kind IN ('MID_COURSE_REMEDIATION',
    'POST_COURSE_REMEDIATION', 'LEARNER_FLAG', 'CONTENT_GAP', 'QUESTION_TOO_EASY', 'QUESTION_TOO_HARD', 'EDGE_SUSPECT',
    'AI_RESULT_REPORT'));

-- An accepted report with points charged refunds them through the same relay as every other grant.
ALTER TABLE reward_grants DROP CONSTRAINT reward_grants_reason_check;
ALTER TABLE reward_grants ADD CONSTRAINT reward_grants_reason_check CHECK (reason IN ('STREAK_MILESTONE', 'KP_MASTERED',
    'DAILY_QUEST', 'BADGE', 'AI_GRADING_REFUND'));
