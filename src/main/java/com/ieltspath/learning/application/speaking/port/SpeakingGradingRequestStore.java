package com.ieltspath.learning.application.speaking.port;

import com.ieltspath.events.grading.SpeakingGradeRequestedV1;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The Speaking submissions sent to grading-service, each once, and still or no longer waiting for an answer. */
public interface SpeakingGradingRequestStore {
    /** {@code quotaDay} is the day whose allowance the submission used. */
    record Request(UUID id, UUID submissionId, UUID userId, LocalDate quotaDay, Instant sentAt, boolean finished) {}

    /** Records the request and queues the event; needs a transaction. */
    void send(SpeakingGradeRequestedV1 event, LocalDate quotaDay, Instant now);

    /** Queues the event of an unanswered request once more; needs a transaction. */
    void sendAgain(SpeakingGradeRequestedV1 event, Instant now);

    /** Row lock on the request; needs a transaction. */
    Optional<Request> lock(UUID requestId);

    /** Locks one unanswered request last sent before {@code lastSentBefore}; needs a transaction. */
    Optional<Request> lockUnanswered(Instant lastSentBefore);

    /** Unanswered requests first sent before {@code sentBefore}, oldest first. */
    List<UUID> findUnanswered(Instant sentBefore, int limit);

    /** Closes the request; {@code outcome} is GRADED or why there is no grade. */
    void finish(UUID requestId, String outcome, Instant now);
}
