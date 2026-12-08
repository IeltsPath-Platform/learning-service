-- A short writing prompt is judged against a checklist, not a band: its graded row has no overall_band.
-- Every other essay keeps the rule that a graded row has a band, including a row whose snapshot names no task.
ALTER TABLE lesson_writing_submissions
    DROP CONSTRAINT lesson_writing_submissions_check;
ALTER TABLE lesson_writing_submissions
    ADD CONSTRAINT lesson_writing_submissions_check CHECK (
        status <> 'GRADED' OR (result IS NOT NULL
                               AND (overall_band IS NOT NULL OR COALESCE(prompt_snapshot->>'task', '') = 'SHORT')
                               AND passed IS NOT NULL
                               AND (debit_ledger_entry_id IS NOT NULL OR point_cost = 0)));
