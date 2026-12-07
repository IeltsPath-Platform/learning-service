package com.ieltspath.learning.application.mockexam.port;

import java.util.Optional;
import java.util.UUID;

/**
 * Assessment's mock exam start, called with the learner's own bearer token. A refusal that will not change on a retry is
 * thrown as {@link com.ieltspath.learning.application.mockexam.exception.MockStartRefusedException}; any other failure is
 * thrown as a 503 {@link com.ieltspath.learning.application.shared.exception.LearningRequestException} and may be retried.
 */
public interface MockExamClient {
    /**
     * Asked before the learner pays: refuses what a start would refuse, or returns the attempt of the exam the learner
     * already has open.
     */
    Optional<UUID> openAttempt(UUID packageVersionId);

    /** Idempotent by {@code requestId}. */
    Start start(UUID requestId, UUID packageVersionId);

    enum Outcome { CREATED, REPLAYED, ALREADY_OPEN }

    record Start(UUID attemptId, Outcome outcome) {}
}