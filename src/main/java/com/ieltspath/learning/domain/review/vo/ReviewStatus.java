package com.ieltspath.learning.domain.review.vo;

/**
 * A review blocks the learner while PENDING; DONE after a passed set, SKIPPED when it gives up on the learner, CANCELLED
 * when the grading that raised it was reported and accepted as wrong. A cancelled review never counts as done or skipped.
 */
public enum ReviewStatus {
    PENDING,
    DONE,
    SKIPPED,
    CANCELLED
}
