-- A lesson and free practice can use the same set, so each keeps its own open attempt: with one open attempt per set,
-- starting the set in one place continued the attempt of the other.
DROP INDEX uq_practice_attempt_open;
CREATE UNIQUE INDEX uq_practice_attempt_open ON practice_attempts (user_id, package_id, origin)
    WHERE submitted_at IS NULL;
