package com.ieltspath.learning.application.writing.port;

import com.ieltspath.events.grading.WritingGradingRequestedV1;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The essays sent to grading-service and still or no longer waiting for an answer. */
public interface WritingGradingRequestStore {
    /** {@code quotaDay} is the day whose allowance the essay used. */
    record Request(UUID id, UUID submissionId, UUID userId, LocalDate quotaDay, Instant sentAt, boolean finished) {}

    /** Records the request, makes the submission wait for it, and queues the event; needs a transaction. */
    void send(WritingGradingRequestedV1 event, LocalDate quotaDay, Instant now);

    /** Queues the event of an unanswered request once more; needs a transaction. */
    void sendAgain(WritingGradingRequestedV1 event, Instant now);

    /** Row lock on the request; needs a transaction. */
    Optional<Request> lock(UUID requestId);

    /** Locks one unanswered request last sent before {@code lastSentBefore}; needs a transaction. */
    Optional<Request> lockUnanswered(Instant lastSentBefore);

    /** Unanswered requests first sent before {@code sentBefore}, oldest first. */
    List<UUID> findUnanswered(Instant sentBefore, int limit);

    /** Closes the request; {@code outcome} is GRADED or why there is no grade. */
    void finish(UUID requestId, String outcome, Instant now);
}