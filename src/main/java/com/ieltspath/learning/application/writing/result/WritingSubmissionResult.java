package com.ieltspath.learning.application.writing.result;

import com.ieltspath.learning.domain.writing.vo.WritingGrade;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * A learner's view of one essay. The grade, points and sample answer are set only when {@code status} is GRADED;
 * {@code code} (PAYMENT_PENDING) or {@code failureCode} (GRADING, FAILED) explain the other states.
 * {@code countsForMastery} says whether this essay is the one that counts toward the learner's mastery for its prompt:
 * true when it holds the prompt, or when nobody does yet (so a first essay, graded or not, counts); false when an
 * earlier essay already holds it, or when the prompt cannot be counted. Null where the view could not tell.
 */
public record WritingSubmissionResult(UUID submissionId, String status, String task, Integer wordCount,
                                      BigDecimal overallBand, Boolean passed, WritingGrade grade,
                                      Integer pointsCharged, String sampleAnswer, String code, String failureCode,
                                      String essayText, Revision revision, Boolean countsForMastery, boolean examinerFallbackAvailable) {
    public WritingSubmissionResult(UUID submissionId, String status, String task, Integer wordCount,
                                   BigDecimal overallBand, Boolean passed, WritingGrade grade, Integer pointsCharged,
                                   String sampleAnswer, String code, String failureCode, String essayText,
                                   Revision revision, Boolean countsForMastery) {
        this(submissionId, status, task, wordCount, overallBand, passed, grade, pointsCharged, sampleAnswer, code,
                failureCode, essayText, revision, countsForMastery, false);
    }
    public WritingSubmissionResult withExaminerFallbackAvailable(boolean available) {
        return new WritingSubmissionResult(submissionId, status, task, wordCount, overallBand, passed, grade,
                pointsCharged, sampleAnswer, code, failureCode, essayText, revision, countsForMastery, available);
    }
    /** For a revision: the version it follows and how its error kinds compare with that version. */
    public record Revision(UUID previousSubmissionId, java.util.List<String> fixedCodes,
                           java.util.List<String> repeatedCodes, java.util.List<String> newCodes) {}

    public WritingSubmissionResult(UUID submissionId, String status, String task, Integer wordCount,
                                   BigDecimal overallBand, Boolean passed, WritingGrade grade, Integer pointsCharged,
                                   String sampleAnswer, String code, String failureCode, String essayText,
                                   Revision revision) {
        this(submissionId, status, task, wordCount, overallBand, passed, grade, pointsCharged, sampleAnswer, code,
                failureCode, essayText, revision, null);
    }

    public WritingSubmissionResult(UUID submissionId, String status, String task, Integer wordCount,
                                   BigDecimal overallBand, Boolean passed, WritingGrade grade, Integer pointsCharged,
                                   String sampleAnswer, String code, String failureCode, String essayText) {
        this(submissionId, status, task, wordCount, overallBand, passed, grade, pointsCharged, sampleAnswer, code,
                failureCode, essayText, null);
    }

    public WritingSubmissionResult(UUID submissionId, String status, String task, Integer wordCount,
                                   BigDecimal overallBand, Boolean passed, WritingGrade grade, Integer pointsCharged,
                                   String sampleAnswer, String code, String failureCode) {
        this(submissionId, status, task, wordCount, overallBand, passed, grade, pointsCharged, sampleAnswer, code,
                failureCode, null);
    }

    /** The same result with its {@code countsForMastery} flag set. */
    public WritingSubmissionResult withCountsForMastery(Boolean counts) {
        return new WritingSubmissionResult(submissionId, status, task, wordCount, overallBand, passed, grade,
                pointsCharged, sampleAnswer, code, failureCode, essayText, revision, counts, examinerFallbackAvailable);
    }
}
