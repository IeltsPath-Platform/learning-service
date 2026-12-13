package com.ieltspath.learning.application.assessment.port;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The placement attempts of the signed-in learner, which the Assessment Service keeps. */
public interface PlacementAttempts {
    record Attempt(UUID packageVersionId, String status, Instant submittedAt) {}

    /**
     * The learner's latest placement attempt that was not cancelled; empty when there is none. Call it outside any
     * transaction.
     */
    Optional<Attempt> latest();
}
