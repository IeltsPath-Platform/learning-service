CREATE TABLE examiner_fallback_sends (
    submission_id uuid PRIMARY KEY,
    user_id uuid NOT NULL,
    skill varchar(16) NOT NULL CHECK (skill IN ('WRITING', 'SPEAKING')),
    sent_day date NOT NULL,
    original_point_cost integer NOT NULL CHECK (original_point_cost >= 0),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX examiner_fallback_sends_user_day_idx ON examiner_fallback_sends (user_id, sent_day);
