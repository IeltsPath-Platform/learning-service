package com.ieltspath.learning.application.review.result;

import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.UUID;
import com.ieltspath.learning.application.curriculum.result.LessonResult;
import com.ieltspath.learning.application.mastery.result.ErrorTrapResult;
import com.ieltspath.learning.application.practice.result.PracticeAttemptView;

/**
 * {@code set} is null once the review is no longer pending and at the theory stage. {@code theory} holds the TEXT
 * blocks that teach the knowledge point ({@code theoryScope = KNOWLEDGE_POINT}) or, when the lesson tags none, every
 * TEXT block ({@code LESSON_FALLBACK}). {@code quickCheck} is non-empty only at the theory stage.
 *
 * <p>{@code state} is {@code DIAGNOSING} while the learner has probes of the prerequisites to answer,
 * {@code WAITING_ON_PREREQUISITES} while the reviews of the gap points are open, otherwise {@code ACTIVE}; in the first
 * two the review gives no set. {@code diagnosticSessionId} is set once a diagnosis was opened for the review.
 *
 * <p>{@code writing} is set only for a Writing review ({@code triggerKind = WRITING_CRITERION}): the reminder (theory stage)
 * carries the learner's own failed sentence when the grade quoted one, and the practice stage carries the open attempt on
 * the short writing prompt, which the learner answers through the practice essay endpoint. Such a review has no
 * {@code set} questions and no {@code quickCheck}.
 */
public record ReviewResult(UUID reviewId, String reviewStatus, UUID lessonId, List<String> theory, ReviewSet set,
                           UUID knowledgePointId, LearningSkill skill, String stage, String theoryReason,
                           String theoryScope, int failedSets, Integer maxFailedSets,
                           List<LessonResult.Question> quickCheck, String state, UUID diagnosticSessionId,
                           boolean blocking, List<UUID> waitingOnReviewIds,
                           @JsonInclude(JsonInclude.Include.NON_NULL) ErrorTrapResult errorTrap,
                           String triggerKind,
                           @JsonInclude(JsonInclude.Include.NON_NULL) WritingReview writing) {
    public static final String ACTIVE = "ACTIVE";
    public static final String DIAGNOSING = "DIAGNOSING";
    public static final String WAITING_ON_PREREQUISITES = "WAITING_ON_PREREQUISITES";

    public ReviewResult(UUID reviewId, String reviewStatus, UUID lessonId, List<String> theory, ReviewSet set,
                        UUID knowledgePointId, LearningSkill skill, String stage, String theoryReason,
                        String theoryScope, int failedSets, Integer maxFailedSets,
                        List<LessonResult.Question> quickCheck, String state, UUID diagnosticSessionId,
                        boolean blocking, List<UUID> waitingOnReviewIds, ErrorTrapResult errorTrap, String triggerKind) {
        this(reviewId, reviewStatus, lessonId, theory, set, knowledgePointId, skill, stage, theoryReason, theoryScope,
                failedSets, maxFailedSets, quickCheck, state, diagnosticSessionId, blocking, waitingOnReviewIds,
                errorTrap, triggerKind, null);
    }

    public ReviewResult(UUID reviewId, String reviewStatus, UUID lessonId, List<String> theory, ReviewSet set,
                        UUID knowledgePointId, LearningSkill skill, String stage, String theoryReason,
                        String theoryScope, int failedSets, Integer maxFailedSets,
                        List<LessonResult.Question> quickCheck) {
        this(reviewId, reviewStatus, lessonId, theory, set, knowledgePointId, skill, stage, theoryReason, theoryScope,
                failedSets, maxFailedSets, quickCheck, ACTIVE, null, true, List.of(), null, null);
    }

    public ReviewResult(UUID reviewId, String reviewStatus, UUID lessonId, List<String> theory, ReviewSet set,
                        UUID knowledgePointId, LearningSkill skill, String stage, String theoryReason,
                        String theoryScope, int failedSets, Integer maxFailedSets,
                        List<LessonResult.Question> quickCheck, String state, UUID diagnosticSessionId,
                        List<UUID> waitingOnReviewIds) {
        this(reviewId, reviewStatus, lessonId, theory, set, knowledgePointId, skill, stage, theoryReason, theoryScope,
                failedSets, maxFailedSets, quickCheck, state, diagnosticSessionId, true, waitingOnReviewIds, null, null);
    }

    public ReviewResult(UUID reviewId, String reviewStatus, UUID lessonId, List<String> theory, ReviewSet set,
                        UUID knowledgePointId, LearningSkill skill, String stage, String theoryReason,
                        String theoryScope, int failedSets, Integer maxFailedSets,
                        List<LessonResult.Question> quickCheck, String state, UUID diagnosticSessionId,
                        List<UUID> waitingOnReviewIds, ErrorTrapResult errorTrap) {
        this(reviewId, reviewStatus, lessonId, theory, set, knowledgePointId, skill, stage, theoryReason, theoryScope,
                failedSets, maxFailedSets, quickCheck, state, diagnosticSessionId, true, waitingOnReviewIds, errorTrap, null);
    }

    public record ReviewSet(UUID reviewSetId, UUID packageId, UUID packageVersionId, String passage, Audio audio,
                            List<LessonResult.Question> questions) {}

    /**
     * The Writing part of a review. {@code attempt} is the open attempt on the short writing prompt at the practice stage
     * (the review's {@code set} then names the review set to answer) and null at the reminder; {@code failedSentence} is
     * the sentence of the learner's graded essay that failed the point, null when the grade quoted none (a band, for
     * example). {@code failedEssay} is that essay, given at the reminder when it was a short answer judged by a checklist,
     * so the learner sees the whole of it again.
     */
    public record WritingReview(@JsonInclude(JsonInclude.Include.NON_NULL) PracticeAttemptView attempt,
                                @JsonInclude(JsonInclude.Include.NON_NULL) FailedSentence failedSentence,
                                @JsonInclude(JsonInclude.Include.NON_NULL) FailedEssay failedEssay) {
        public WritingReview(PracticeAttemptView attempt, FailedSentence failedSentence) {
            this(attempt, failedSentence, null);
        }
    }

    /** The learner's failed short answer: its submission, the prompt it answered and what the prompt checked. */
    public record FailedEssay(UUID submissionId, String prompt, List<LessonResult.ChecklistCriterion> checklist) {}

    /** The learner's own words that failed the point, why, and how to fix them; {@code reason} and {@code fix} may be null. */
    public record FailedSentence(String excerpt,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String reason,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String fix) {}

    /** Review audio never carries the transcript before the set is answered. */
    public record Audio(String mediaUrl, Integer durationSeconds) {}
}
