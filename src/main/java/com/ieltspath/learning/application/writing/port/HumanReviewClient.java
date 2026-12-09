package com.ieltspath.learning.application.writing.port;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Mentor review of an essay: the human-grading credit (Access, with the learner's own bearer token) and the independent
 * review (Assessment). Failures are thrown as
 * {@link com.ieltspath.learning.application.shared.exception.LearningRequestException}: {@code 402} when the learner has no
 * credit, {@code 409} for a credit conflict, {@code 503} when a service cannot be reached.
 */
public interface HumanReviewClient {
    /**
     * Spends one credit for the essay; idempotent by {@code submissionId}. {@code charged} tells whether this call spent
     * it: only a call that did may give it back.
     */
    CreditCharge consumeCredit(UUID submissionId);

    /** Gives the credit of an essay back, for a review that could not be created; idempotent. */
    void refundCredit(UUID submissionId);

    /**
     * Idempotent by {@code requestId}; returns the id of the independent review submission. A review that Assessment
     * refused outright fails with code {@code HUMAN_GRADING_CONFLICT}, {@code EXAMINER_UNAVAILABLE} (the chosen examiner
     * is full, not accepting or unknown) or {@code HUMAN_REVIEW_REJECTED}: nothing was created. Any other failure (timeout, server error, no connection) may have left a review behind.
     */
    UUID createReview(CreateReview request);

    /**
     * Same contract as {@link #createReview}, for a Speaking answer: Assessment keeps the recordings (by storage key, never
     * shown to the examiner) and the examiner grades the four Speaking criteria.
     */
    UUID createSpeakingReview(CreateSpeakingReview request);

    /** The review as the learner may see it; grade fields are null while it is PENDING or CANCELLED. */
    Review fetchReview(UUID reviewSubmissionId, UUID learnerId);

    /**
     * A short-lived address to listen to the examiner's recorded model answer for one question of the learner's own finished
     * review. Fails with {@code 404} when the examiner recorded none for that question or the file is past its retention.
     */
    AudioUrl modelAnswerUrl(UUID reviewSubmissionId, int index);

    record AudioUrl(String url, int expiresInSeconds) {}

    /**
     * Gives up a late review whose examiner can no longer be changed; idempotent. Fails with {@code
     * REVIEW_CANCEL_NOT_ALLOWED} (409) when it is not late yet or an examiner change is left, and with {@code
     * HUMAN_GRADING_CONFLICT} (409) when the examiner graded it in the meantime.
     */
    Review cancelReview(UUID reviewSubmissionId);

    record CreditCharge(int remainingCredits, boolean charged) {}

    /**
     * {@code examinerId} is the examiner the learner chose; only that examiner receives the essay. {@code images} are the
     * chart images of the prompt the learner saw, so the examiner reads the essay against the same Task 1 chart.
     */
    record CreateReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String task,
                        String promptStem, List<PromptImage> images, String essay, String rubricCode, Integer rubricVersion,
                        UUID examinerId, List<ChecklistItem> checklist, List<ChecklistItem> taskPoints, String systemReason) {
        public CreateReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String task,
                            String promptStem, List<PromptImage> images, String essay, String rubricCode,
                            Integer rubricVersion, UUID examinerId, List<ChecklistItem> checklist, List<ChecklistItem> taskPoints) {
            this(requestId, learnerId, sourceSubmissionId, source, task, promptStem, images, essay, rubricCode,
                    rubricVersion, examinerId, checklist, taskPoints, null);
        }
        public CreateReview {
            images = images == null ? List.of() : List.copyOf(images);
            checklist = checklist == null ? List.of() : List.copyOf(checklist);
            taskPoints = taskPoints == null ? List.of() : List.copyOf(taskPoints);
        }

        public CreateReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String task,
                            String promptStem, List<PromptImage> images, String essay, String rubricCode,
                            Integer rubricVersion, UUID examinerId, List<ChecklistItem> checklist) {
            this(requestId, learnerId, sourceSubmissionId, source, task, promptStem, images, essay, rubricCode,
                    rubricVersion, examinerId, checklist, List.of());
        }

        /** A review graded on a rubric: no checklist. */
        public CreateReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String task,
                            String promptStem, List<PromptImage> images, String essay, String rubricCode,
                            Integer rubricVersion, UUID examinerId) {
            this(requestId, learnerId, sourceSubmissionId, source, task, promptStem, images, essay, rubricCode,
                    rubricVersion, examinerId, List.of());
        }
    }

    /**
     * One thing a short writing answer must do, as the examiner reads it. A short writing review ({@code task} SHORT) has
     * no rubric: {@code rubricCode} and {@code rubricVersion} are null and the examiner judges these items instead.
     */
    record ChecklistItem(String code, String criterion) {}

    /** The examiner's judgment of one checklist item: {@code PASS} or {@code FAIL}. */
    record ChecklistMark(String code, String judgment) {}

    record TaskPointMark(String code, String judgment, String criterion) {}

    /**
     * {@code promptStem} names the test and the parts; {@code recordings} are in the order the answers were given.
     * {@code source} is {@code LESSON} for an answer of a lesson's practice attempt and {@code PRACTICE} for free speaking
     * practice, so the examiner's queue tells the two apart.
     */
    record CreateSpeakingReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String promptStem,
                                List<SpeakingRecording> recordings, String rubricCode, Integer rubricVersion,
                                UUID examinerId, String systemReason) {
        public CreateSpeakingReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String promptStem,
                                    List<SpeakingRecording> recordings, String rubricCode, Integer rubricVersion, UUID examinerId) {
            this(requestId, learnerId, sourceSubmissionId, source, promptStem, recordings, rubricCode, rubricVersion, examinerId, null);
        }
        public CreateSpeakingReview {
            recordings = recordings == null ? List.of() : List.copyOf(recordings);
        }
    }

    record SpeakingRecording(int partNo, int questionNo, String question, String objectKey, long durationMs) {}

    record PromptImage(String url, String altText) {}

    /**
     * {@code examinerId} is who the learner chose; the learner looks the examiner's profile up in User Service.
     * {@code speakingDetail} is what a Speaking examiner added to the bands (notes pinned to a moment of a recording, a comment
     * and a better way to say it for each question, a structured summary), passed on as Assessment sent it; null otherwise.
     * {@code checklist} is the examiner's judgment of each item of a short writing review, which has no band and no
     * criteria; null for every other review.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record Review(UUID reviewSubmissionId, String status, BigDecimal band, List<Criterion> criteria,
                  List<String> errorCodes, String feedback, List<Annotation> annotations, UUID examinerId,
                  com.fasterxml.jackson.databind.JsonNode speakingDetail, List<ChecklistMark> checklist, boolean systemSent,
                  List<TaskPointMark> taskPoints) {
        public Review(UUID reviewSubmissionId, String status, BigDecimal band, List<Criterion> criteria,
                      List<String> errorCodes, String feedback, List<Annotation> annotations, UUID examinerId,
                      com.fasterxml.jackson.databind.JsonNode speakingDetail, List<ChecklistMark> checklist, boolean systemSent) {
            this(reviewSubmissionId, status, band, criteria, errorCodes, feedback, annotations, examinerId,
                    speakingDetail, checklist, systemSent, null);
        }
        public Review(UUID reviewSubmissionId, String status, BigDecimal band, List<Criterion> criteria,
                      List<String> errorCodes, String feedback, List<Annotation> annotations, UUID examinerId,
                      com.fasterxml.jackson.databind.JsonNode speakingDetail, List<ChecklistMark> checklist) {
            this(reviewSubmissionId, status, band, criteria, errorCodes, feedback, annotations, examinerId,
                    speakingDetail, checklist, false);
        }
        public Review(UUID reviewSubmissionId, String status, BigDecimal band, List<Criterion> criteria,
                      List<String> errorCodes, String feedback, List<Annotation> annotations, UUID examinerId,
                      com.fasterxml.jackson.databind.JsonNode speakingDetail) {
            this(reviewSubmissionId, status, band, criteria, errorCodes, feedback, annotations, examinerId,
                    speakingDetail, null);
        }

        public Review(UUID reviewSubmissionId, String status, BigDecimal band, List<Criterion> criteria,
                      List<String> errorCodes, String feedback, List<Annotation> annotations, UUID examinerId) {
            this(reviewSubmissionId, status, band, criteria, errorCodes, feedback, annotations, examinerId, null);
        }
    }

    record Criterion(String criterion, BigDecimal band, String comment) {}

    /**
     * An error the examiner marked in the essay: {@code start} and {@code end} are UTF-16 offsets, {@code end}
     * exclusive. {@code errorCode} is absent while the code is still in review; the excerpt and suggestion remain.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record Annotation(String excerpt, Integer start, Integer end, String errorCode, String suggestion) {}
}
