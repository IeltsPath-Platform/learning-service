-- A review whose cause was withdrawn (the AI grading that raised it was reported and accepted) is CANCELLED: it is neither
-- done nor skipped, and it no longer waits for the learner.
ALTER TABLE review_items DROP CONSTRAINT review_items_status_check;
ALTER TABLE review_items ADD CONSTRAINT review_items_status_check CHECK (status IN ('PENDING', 'DONE', 'SKIPPED', 'CANCELLED'));
