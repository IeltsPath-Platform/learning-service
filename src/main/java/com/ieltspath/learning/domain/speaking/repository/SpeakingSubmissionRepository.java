package com.ieltspath.learning.domain.speaking.repository;

import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;

import java.util.List;
import java.util.Optional;
import java.time.Instant;
import java.util.UUID;

public interface SpeakingSubmissionRepository {
    Optional<SpeakingSubmission> findByRequestId(UUID requestId);

    Optional<SpeakingSubmission> findById(UUID id);

    Optional<SpeakingSubmission> findOwned(UUID id, UUID userId);

    /** Locks the row; call it inside a transaction that already holds the learner's lock. */
    Optional<SpeakingSubmission> findForUpdate(UUID id);

    /** Submissions of the learner still waiting for a grade. */
    List<SpeakingSubmission> findActive(UUID userId);

    /** The learner's submissions for the test that were sent to an examiner and are still marked as waiting for one. */
    List<SpeakingSubmission> findAwaitingExaminer(UUID userId, UUID packageVersionId);

    /** The learner's newest submission for a practice attempt, whatever its status. */
    Optional<SpeakingSubmission> findLatestForAttempt(UUID userId, UUID practiceAttemptId);

    /**
     * Claims one queued, retryable or stale grading row atomically across service instances. A retryable row is claimed
     * once it has not changed since {@code retryBefore}; a row still marked as being worked on, once it has not changed
     * since {@code staleBefore}. A submission sent to grading-service is never claimed.
     */
    Optional<SpeakingSubmission> claimNext(Instant staleBefore, Instant retryBefore, int maxAttempts);

    /**
     * The submissions waiting for a grade that were not sent to grading-service, oldest first, under the same two limits
     * as {@link #claimNext}.
     */
    List<Unsent> findUnsent(Instant staleBefore, Instant retryBefore, int limit);

    /** Locks a submission of {@link #findUnsent}; empty when it no longer waits to be sent. Needs a transaction. */
    Optional<SpeakingSubmission> lockUnsent(UUID id, Instant staleBefore, Instant retryBefore);

    record Unsent(UUID id, UUID userId) { }

    /** Moves {@code updated_at} of a submission being graded to now, so a long run is not taken for a stuck one. */
    void touch(UUID id);

    /** The questions' context captured when the learner completed the submission; empty for an older submission. */
    Optional<String> findGradingContext(UUID submissionId);

    /** Keeps the first context saved for the submission; a later call changes nothing. */
    void saveGradingContext(UUID submissionId, String contextJson);

    Optional<String> findAnalysis(UUID submissionId, UUID questionVersionId);

    void saveAnalysis(UUID submissionId, UUID questionVersionId, String analysisJson);

    List<SpeakingSubmission> findExpiredBefore(Instant cutoff, int limit);

    boolean deleteExpired(UUID id, Instant cutoff);
    boolean preparePurge(UUID id, Instant cutoff);
    List<RecordingPurge> claimRecordingPurges(Instant now, int limit);
    void finishRecordingPurge(UUID id);
    record RecordingPurge(UUID submissionId, List<String> objectKeys) { }

    /** Inserts a new submission with its empty recordings, or updates an existing one and its recordings. */
    void save(SpeakingSubmission submission);
}
