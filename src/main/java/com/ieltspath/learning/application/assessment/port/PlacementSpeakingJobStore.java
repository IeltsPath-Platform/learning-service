package com.ieltspath.learning.application.assessment.port;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Learning's copy of the test Speaking grading-service grades, and the outbox of the events Learning sends to other
 * services.
 */
public interface PlacementSpeakingJobStore {
    /**
     * What the learner may read of a job; {@code result} is JSON and null unless graded, {@code completedAt} is when the
     * job finished and null while it has not. {@code failureCode} is why there is no grade.
     */
    record Stored(String status, String result, Instant completedAt, String failureCode) {
        public Stored(String status, String result) { this(status, result, null, null); }
    }

    Optional<Stored> findOwned(UUID attemptId, UUID userId);

    /** Keeps the recordings Assessment sent to grading-service, waiting for their answer; a known attempt is left as it is. */
    void addSent(UUID requestId, UUID attemptId, UUID userId, String payload);

    /**
     * Stores the answer to {@link #addSent} once; it is also kept when it comes before the request.
     *
     * @param failureCode why there is no grade; null for a graded test
     * @param result      the graded result as JSON; null when grading failed
     */
    void completeSent(UUID requestId, UUID attemptId, UUID userId, String failureCode, String result, Instant completedAt);

    /**
     * Adds an event to publish, in the caller's transaction; an event already stored under {@code id} is kept as it is. The
     * correlation id and the trace context are those of the caller. The outbox serves every event Learning sends to
     * another service besides points grants, not only placement Speaking.
     */
    void appendOutbox(UUID id, String eventType, String payload, Instant createdAt);
}
