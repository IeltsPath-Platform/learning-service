ALTER TABLE topic_test_assignments
    ADD COLUMN awaiting_examiner boolean NOT NULL DEFAULT false,
    ADD COLUMN counted_first_test boolean NOT NULL DEFAULT false;

ALTER TABLE practice_test_assignments
    ADD COLUMN awaiting_examiner boolean NOT NULL DEFAULT false;
