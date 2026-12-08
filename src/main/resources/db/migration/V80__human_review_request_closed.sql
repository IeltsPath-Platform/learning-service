-- A Mentor review that was cancelled, or closed by Assessment because nobody graded it, no longer holds the lesson block
-- it was asked for. The request row stays (the credit went back with it); this marks it closed.
ALTER TABLE human_review_requests ADD COLUMN closed_at TIMESTAMPTZ;
