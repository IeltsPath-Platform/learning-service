package com.ieltspath.learning.domain.review.repository;

import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.service.ReviewRule.ReviewCandidate;
import com.ieltspath.learning.domain.review.vo.BlockingReviewSummary;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.review.vo.PracticeReviewCandidate;
import com.ieltspath.learning.domain.review.vo.PracticeReviewState;
import com.ieltspath.learning.domain.review.vo.PromotedReview;
import com.ieltspath.learning.domain.review.vo.ReviewListEntry;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.review.vo.TopicReviewSnapshot;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface ReviewItemRepository {
    /** The learner's review with its open set and failed set count; empty for another learner's review. */
    Optional<ReviewItem> findOwned(UUID userId, UUID reviewId);

    List<PendingReview> findPending(UUID userId);

    /**
     * The learner's blocking review of each of these knowledge points, in whatever state it is, for the knowledge tree to keep
     * a finished review on the map. A point holds at most one PENDING review; when it has none, the latest of its finished
     * ones is returned. Points without a blocking review are absent.
     */
    Map<UUID, BlockingReviewSummary> findBlockingByPoint(UUID userId, Collection<UUID> knowledgePointIds);

    List<PracticeReviewState> findPracticeByLessons(UUID userId, Collection<UUID> lessonIds);

    TopicReviewSnapshot findForTopic(UUID userId, Collection<UUID> lessonIds);

    void insertPracticePending(UUID userId, List<PracticeReviewCandidate> candidates);

    List<ReviewListEntry> list(UUID userId, ReviewStatus status, LearningSkill skill, int limit);

    void backfillMissingSkill(UUID userId);

    /** Adds PENDING reviews; a knowledge point that already has one keeps it. */
    void insertPending(UUID userId, List<ReviewCandidate> candidates);

    /**
     * As {@link #insertPending(UUID, List)} with the given kind (for example {@code FREE_PRACTICE_TEST}); when
     * {@code blocking} is false the reviews are optional.
     */
    void insertPending(UUID userId, List<ReviewCandidate> candidates, boolean blocking, String triggerKind);

    /**
     * As {@link #insertPending(UUID, List, boolean, String)}, remembering the Practice attempt whose answers raised the
     * reviews, so a report of one of those answers can find them again.
     */
    void insertPending(UUID userId, List<ReviewCandidate> candidates, boolean blocking, String triggerKind,
                       UUID sourceAttemptId);

    /**
     * Makes the learner's optional PENDING reviews of these knowledge points blocking, with the new trigger. A
     * knowledge point can hold only one PENDING review, so a wrong answer in the main flow upgrades the optional one.
     */
    void promoteToBlocking(UUID userId, Collection<UUID> knowledgePointIds, String triggerKind);

    /**
     * Makes the learner's optional PENDING reviews of these knowledge points blocking when the system raised them
     * itself (trigger {@code PRACTICE} or {@code ERROR_PATTERN}); reviews the learner picked from the basket stay
     * optional. The trigger is kept. Returns the reviews it changed.
     */
    List<PromotedReview> promoteSuggestionsToBlocking(UUID userId, Collection<UUID> knowledgePointIds);

    /**
     * Makes the examiner's escalation: the learner's optional PENDING {@code WRITING_CRITERION} reviews of these knowledge
     * points become blocking, but only those raised by an essay other than {@code gradedSubmissionId}. A review with no
     * recorded essay counts as another essay. Returns the reviews it changed.
     */
    List<PromotedReview> promoteCriterionReviewsToBlocking(UUID userId, Collection<UUID> knowledgePointIds,
                                                           UUID gradedSubmissionId);

    /**
     * Closes the learner's optional PENDING {@code WRITING_CRITERION} reviews of these points as done: the examiner grades
     * the criterion at or above the pass band, so the review is no longer needed. Blocking reviews are not closed.
     */
    void closeOptionalCriterionReviews(UUID userId, Collection<UUID> knowledgePointIds);

    /**
     * Cancels the learner's optional PENDING criterion reviews ({@code WRITING_CRITERION} or {@code SPEAKING_CRITERION})
     * that the grade of this submission raised: the grade was reported and accepted as wrong. A blocking review, a
     * review another submission raised, and one finished already stay as they are.
     *
     * @return how many reviews were cancelled
     */
    int cancelOptionalCriterionReviewsFrom(UUID userId, UUID submissionId);

    /**
     * Cancels the learner's optional PENDING {@code ERROR_PATTERN} reviews that the Practice attempt raised for these
     * parent knowledge points, because the trap evidence that raised them was taken back. Reviews of other attempts, and
     * reviews raised before attempts were remembered, stay.
     *
     * @return how many reviews were cancelled
     */
    int cancelOptionalErrorPatternReviewsFrom(UUID userId, UUID practiceAttemptId, Collection<UUID> parentKnowledgePointIds);

    /**
     * Releases the learner's blocking PENDING Practice reviews that the practice attempt raised for these knowledge
     * points, the way the failed-set limit releases a review ({@link ReviewItem#release()}): each stays PENDING as an
     * unblocked optional review.
     *
     * @return the ids of the reviews released
     */
    List<UUID> releaseBlockingPracticeReviews(UUID userId, UUID practiceAttemptId, Collection<UUID> knowledgePointIds);

    /**
     * Starts optional PENDING criterion reviews (trigger {@code WRITING_CRITERION} or {@code SPEAKING_CRITERION}), each
     * remembering the submission whose grade found the criterion weak. A point with a PENDING review is skipped.
     */
    void insertCriterionPending(UUID userId, UUID lessonId, LearningSkill skill, String triggerKind,
                                Collection<FailedWritingCriterion> criteria);

    /** Starts an optional PENDING review; false when the knowledge point already has a PENDING review. */
    boolean insertOptional(UUID userId, UUID reviewId, UUID knowledgePointId, UUID lessonId, LearningSkill skill,
                           String triggerKind);

    /**
     * The essay whose grade raised the learner's criterion review; empty when the review is not the learner's or no essay
     * was recorded for it.
     */
    Optional<UUID> sourceSubmissionOf(UUID userId, UUID reviewId);

    /**
     * The lesson of the learner's PENDING Writing review ({@code WRITING_CRITERION}) whose open set is this package; empty
     * when no such review is waiting for an answer on the package.
     */
    Optional<UUID> lessonOfOpenWritingSet(UUID userId, UUID packageId);

    /** Writes the review's status and the set it assigned or answered since loading. */
    void save(ReviewItem review);

    void deleteOpenSet(UUID userId, UUID reviewId, UUID setId);

    /** Packages the learner has been given in any review. */
    List<UUID> assignedPackageIds(UUID userId);
}
