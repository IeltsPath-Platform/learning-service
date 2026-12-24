-- Learning's copy of the essays of Assessment tests that grading-service grades: one row per essay, stored when it is sent
-- and completed when its answer arrives. The learner reads the full detail here; Assessment keeps only the band.
CREATE TABLE test_essay_grades (
    request_id UUID PRIMARY KEY,
    attempt_id UUID NOT NULL,
    attempt_item_id UUID NOT NULL UNIQUE,
    user_id UUID NOT NULL,
    question_version_id UUID NOT NULL,
    stem TEXT NOT NULL,
    task VARCHAR(20) NOT NULL,
    pass_band NUMERIC(3, 1),
    essay_text TEXT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PROCESSING' CHECK (status IN ('PROCESSING', 'GRADED', 'FAILED')),
    failure_code VARCHAR(100),
    -- The essay with its grade, in the shape essay_grading_jobs.result lists; null until the answer arrives.
    result JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ
);

CREATE INDEX idx_test_essay_grades_attempt ON test_essay_grades (attempt_id);
CREATE INDEX idx_test_essay_grades_user ON test_essay_grades (user_id);

-- Every essay of an Assessment test Learning knows, whoever graded it: grading-service (the table above), or Learning
-- itself, where one job holds all essays of an attempt.
CREATE VIEW assessment_essays AS
SELECT j.user_id,
       j.attempt_id,
       (sent.item ->> 'attempt_item_id')::uuid AS attempt_item_id,
       (sent.item ->> 'question_version_id')::uuid AS question_version_id,
       sent.item ->> 'stem' AS stem,
       sent.item ->> 'task' AS task,
       sent.position,
       j.status,
       graded.item AS result,
       j.completed_at
FROM essay_grading_jobs j
CROSS JOIN LATERAL jsonb_array_elements(j.payload -> 'data' -> 'items') WITH ORDINALITY AS sent(item, position)
LEFT JOIN LATERAL jsonb_array_elements(
        CASE WHEN jsonb_typeof(j.result) = 'array' THEN j.result ELSE '[]'::jsonb END) AS graded(item)
    ON graded.item ->> 'attemptItemId' = sent.item ->> 'attempt_item_id'
UNION ALL
SELECT user_id, attempt_id, attempt_item_id, question_version_id, stem, task, 0, status, result, completed_at
FROM test_essay_grades;
