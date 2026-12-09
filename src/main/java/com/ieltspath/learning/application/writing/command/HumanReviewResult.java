package com.ieltspath.learning.application.writing.command;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * An examiner's finished standalone Writing review as Assessment reports it: each criterion's band, and each error code with
 * how often the examiner marked it. It carries no essay text, comment or examiner identity.
 *
 * <p>A short writing review has no criterion bands: its {@code criteria} are empty and {@code checklist} holds the examiner's
 * PASS or FAIL for each item. {@code checklist} is null for every other review.
 */
public record HumanReviewResult(UUID eventId, UUID learnerId, UUID reviewSubmissionId, UUID sourceSubmissionId,
                                List<Criterion> criteria, List<ErrorCount> errorCodes, List<ChecklistMark> checklist,
                                List<ChecklistMark> taskPoints) {
    public HumanReviewResult {
        criteria = List.copyOf(criteria);
        errorCodes = List.copyOf(errorCodes);
        checklist = checklist == null ? null : List.copyOf(checklist);
        taskPoints = taskPoints == null ? null : List.copyOf(taskPoints);
    }

    public HumanReviewResult(UUID eventId, UUID learnerId, UUID reviewSubmissionId, UUID sourceSubmissionId,
                             List<Criterion> criteria, List<ErrorCount> errorCodes, List<ChecklistMark> checklist) {
        this(eventId, learnerId, reviewSubmissionId, sourceSubmissionId, criteria, errorCodes, checklist, null);
    }

    /** A review graded on a rubric: no checklist. */
    public HumanReviewResult(UUID eventId, UUID learnerId, UUID reviewSubmissionId, UUID sourceSubmissionId,
                             List<Criterion> criteria, List<ErrorCount> errorCodes) {
        this(eventId, learnerId, reviewSubmissionId, sourceSubmissionId, criteria, errorCodes, null);
    }

    /** One criterion as the examiner named it ({@code taskResponse}, {@code coherence}, {@code lexical}, {@code grammar}). */
    public record Criterion(String criterion, BigDecimal band) { }

    /** An error code and how often the examiner marked it; at least 1. */
    public record ErrorCount(String code, int count) { }

    /** The examiner's judgment of one checklist item: {@code PASS} or {@code FAIL}. */
    public record ChecklistMark(String code, String judgment) {
        public static final String PASS = "PASS";
        public static final String FAIL = "FAIL";

        public boolean passed() {
            return PASS.equals(judgment);
        }
    }
}
