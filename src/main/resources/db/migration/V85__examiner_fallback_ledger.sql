ALTER TABLE examiner_fallback_sends
    ADD COLUMN generation integer NOT NULL DEFAULT 1 CHECK (generation > 0),
    ADD COLUMN ledger_entry_id uuid,
    ADD COLUMN review_submission_id uuid,
    ADD COLUMN closed_at timestamptz,
    ADD COLUMN completed_at timestamptz,
    ADD COLUMN released boolean NOT NULL DEFAULT false;
ALTER TABLE examiner_fallback_sends DROP CONSTRAINT examiner_fallback_sends_pkey;
ALTER TABLE examiner_fallback_sends ADD PRIMARY KEY (submission_id, generation);
CREATE UNIQUE INDEX examiner_fallback_sends_review_idx ON examiner_fallback_sends(review_submission_id);
UPDATE examiner_fallback_sends f SET review_submission_id=r.review_submission_id
    FROM human_review_requests r WHERE f.submission_id=r.submission_id AND f.skill='WRITING';
UPDATE examiner_fallback_sends f SET review_submission_id=r.review_submission_id
    FROM speaking_human_review_requests r WHERE f.submission_id=r.submission_id AND f.skill='SPEAKING';

ALTER TABLE speaking_submissions ADD COLUMN recordings_expired_at timestamptz;
CREATE TABLE speaking_recording_purges (
    submission_id uuid PRIMARY KEY,
    object_keys jsonb NOT NULL,
    available_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
