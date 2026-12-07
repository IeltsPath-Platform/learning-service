package com.ieltspath.learning.domain.speaking.repository;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/** The grade an examiner gave a Speaking answer of a lesson's practice attempt, once Learning has read it. */
public interface SpeakingExaminerOutcomeRepository {
    /** Keeps the grade; false when the submission already has one, so a repeated event changes nothing. */
    boolean insertIfAbsent(UUID submissionId, UUID userId, UUID reviewSubmissionId, BigDecimal overallBand,
                           String signalsJson);

    Optional<Outcome> find(UUID submissionId);

    /** The overall band and the {@code signals} JSON (usable flag, criteria with their knowledge points, no errors). */
    record Outcome(BigDecimal overallBand, String signalsJson) { }
}
