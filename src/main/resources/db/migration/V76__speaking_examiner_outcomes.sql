-- The grade an examiner gave a Speaking answer of a lesson's practice attempt, kept as Learning reads it: the overall band and
-- the four criterion bands with the knowledge point each maps to. The attempt turns it into mastery evidence when the learner
-- submits it, exactly as it does for an AI grade. One row per submission: a repeated event changes nothing.
CREATE TABLE speaking_examiner_outcomes (
    submission_id UUID PRIMARY KEY REFERENCES speaking_submissions(id) ON DELETE CASCADE,
    user_id UUID NOT NULL,
    review_submission_id UUID NOT NULL UNIQUE,
    overall_band NUMERIC(3, 1) NOT NULL,
    signals JSONB NOT NULL,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_speaking_examiner_outcomes_user ON speaking_examiner_outcomes(user_id);
