package com.ieltspath.learning.application.writing.port;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The essays of Assessment tests that grading-service grades, each kept from the moment it is sent. */
public interface TestEssayGradeStore {
    record SentEssay(UUID requestId, UUID attemptId, UUID attemptItemId, UUID userId, UUID questionVersionId, String stem,
                     String task, BigDecimal passBand, String essayText) { }

    /** Does nothing when the essay is already stored. */
    void add(SentEssay essay);

    Optional<SentEssay> find(UUID requestId);

    /**
     * Stores the outcome once; an essay that already has one keeps it.
     *
     * @param failureCode why there is no grade; null for a graded essay
     * @param result      the essay with its grade, as JSON
     * @return whether this call stored it
     */
    boolean complete(UUID requestId, String failureCode, String result, Instant completedAt);
}
