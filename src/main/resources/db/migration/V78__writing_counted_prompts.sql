-- The writing prompts whose first successful grading already counts toward a learner's mastery. One row per learner and
-- prompt (question): every later essay on the same prompt is graded and commented but writes no evidence.
-- submission_ref names the essay that holds the prompt: the writing submission id for LESSON and PRACTICE, and a
-- reference derived from the attempt and the question for ASSESSMENT.
CREATE TABLE writing_counted_prompts (
    user_id        UUID        NOT NULL,
    question_id    UUID        NOT NULL,
    source         TEXT        NOT NULL,
    submission_ref UUID        NOT NULL,
    counted_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, question_id),
    CONSTRAINT ck_writing_counted_prompts_source CHECK (source IN ('LESSON', 'PRACTICE', 'ASSESSMENT'))
);

CREATE INDEX idx_writing_counted_prompts_ref ON writing_counted_prompts (user_id, submission_ref);

-- The question an essay answered, kept next to its question version. Rows written before this column stay NULL.
ALTER TABLE lesson_writing_submissions ADD COLUMN question_id UUID;
