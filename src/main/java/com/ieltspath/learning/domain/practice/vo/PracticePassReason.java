package com.ieltspath.learning.domain.practice.vo;

/**
 * Why a lesson's Practice is cleared. {@code FIRST_SUBMISSION} is a submission that reached the pass mark (the first
 * one or a retry). {@code ALL_SETS_ATTEMPTED} is no longer derived; it stays readable for passes stored before.
 */
public enum PracticePassReason {
    FIRST_SUBMISSION, REVIEW_FINISHED, ALL_SETS_ATTEMPTED, NO_PRACTICE
}
