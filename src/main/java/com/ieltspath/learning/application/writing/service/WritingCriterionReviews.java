package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.service.WritingCriterionReviewRule;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Optional reviews for the criteria of an essay or a recording that fell below the pass band. Called under the learner
 * lock, in the same transaction that records the evidence.
 */
@Service
public class WritingCriterionReviews {
    private static final int MIN_SET_QUESTIONS = 3;
    private static final String WRITING_TRIGGER = "WRITING_CRITERION";
    private static final String SPEAKING_TRIGGER = "SPEAKING_CRITERION";
    private final ReviewItemRepository reviews;
    private final PracticeAttemptRepository attempts;
    private final PracticeContent content;
    private final int limit;
    private final int speakingLimit;
    private final WritingCriterionReviewRule rule = new WritingCriterionReviewRule();

    public WritingCriterionReviews(ReviewItemRepository reviews, PracticeAttemptRepository attempts,
                                   PracticeContent content,
                                   @Value("${learning.writing.criterion-review-limit:2}") int limit,
                                   @Value("${learning.speaking.criterion-review-limit:2}") int speakingLimit) {
        if (limit < 0) throw new IllegalArgumentException("criterion-review-limit must not be negative");
        if (speakingLimit < 0) throw new IllegalArgumentException("speaking criterion-review-limit must not be negative");
        this.reviews = reviews;
        this.attempts = attempts;
        this.content = content;
        this.limit = limit;
        this.speakingLimit = speakingLimit;
    }

    public void create(UUID userId, UUID lessonId, Collection<FailedWritingCriterion> failedCriteria) {
        create(userId, lessonId, failedCriteria, limit);
    }

    /** At most this many Writing reviews per submission. */
    public int writingLimit() {
        return limit;
    }

    /** Speaking criteria as {@link #createWithAvailability}: the availability was read before the learner's lock. */
    public void createSpeakingWithAvailability(UUID userId, UUID lessonId, Collection<FailedWritingCriterion> failedCriteria,
                                               Map<UUID, Integer> available) {
        if (lessonId == null || speakingLimit <= 0 || failedCriteria.isEmpty()) return;
        Set<UUID> pending = reviews.findPending(userId).stream().map(review -> review.knowledgePointId())
                .collect(Collectors.toSet());
        List<FailedWritingCriterion> selected = rule.select(failedCriteria, pending, available, speakingLimit);
        reviews.insertCriterionPending(userId, lessonId, LearningSkill.SPEAKING, SPEAKING_TRIGGER, selected);
    }

    /** As {@link #create(UUID, UUID, Collection)} with at most {@code maxReviews} new reviews, for callers that share a cap. */
    /**
     * The practice sets still unseen for the points of these weak criteria. Read before the learner's lock and transaction, as
     * {@link #createWithAvailability} needs it: a Content call never runs under the lock.
     */
    public Map<UUID, Integer> availabilityOf(UUID userId, Collection<FailedWritingCriterion> failedCriteria) {
        if (failedCriteria.isEmpty()) return Map.of();
        List<UUID> pointIds = candidatePoints(failedCriteria, Set.of());
        Set<UUID> excluded = new HashSet<>(attempts.revealedPackageIds(userId));
        excluded.addAll(reviews.assignedPackageIds(userId));
        Map<UUID, Integer> available = content.practiceSetAvailability(pointIds,
                excluded.stream().sorted(Comparator.comparing(UUID::toString)).toList(), MIN_SET_QUESTIONS);
        return available == null ? Map.of() : available;
    }

    /** As {@link #create(UUID, UUID, Collection, int)} with the availability read by {@link #availabilityOf}; no Content call. */
    public void createWithAvailability(UUID userId, UUID lessonId, Collection<FailedWritingCriterion> failedCriteria,
                                       int maxReviews, Map<UUID, Integer> available) {
        createWithAvailability(userId, lessonId, failedCriteria, maxReviews, available, LearningSkill.WRITING, WRITING_TRIGGER);
    }

    /** As {@link #createWithAvailability}, for the criteria of a recorded answer: Speaking points under their own trigger. */
    public void createForSpeakingWithAvailability(UUID userId, UUID lessonId,
                                                  Collection<FailedWritingCriterion> failedCriteria, int maxReviews,
                                                  Map<UUID, Integer> available) {
        createWithAvailability(userId, lessonId, failedCriteria, maxReviews, available, LearningSkill.SPEAKING,
                SPEAKING_TRIGGER);
    }

    private void createWithAvailability(UUID userId, UUID lessonId, Collection<FailedWritingCriterion> failedCriteria,
                                        int maxReviews, Map<UUID, Integer> available, LearningSkill skill,
                                        String triggerKind) {
        if (lessonId == null || maxReviews <= 0 || failedCriteria.isEmpty()) return;
        Set<UUID> pending = reviews.findPending(userId).stream().map(review -> review.knowledgePointId())
                .collect(Collectors.toSet());
        List<FailedWritingCriterion> selected = rule.select(failedCriteria, pending, available, maxReviews);
        reviews.insertCriterionPending(userId, lessonId, skill, triggerKind, selected);
    }

    public void create(UUID userId, UUID lessonId, Collection<FailedWritingCriterion> failedCriteria, int maxReviews) {
        create(userId, lessonId, failedCriteria, maxReviews, LearningSkill.WRITING, WRITING_TRIGGER);
    }

    /** The criteria of a recorded answer, reviewed as Speaking points under their own trigger. */
    public void createForSpeaking(UUID userId, UUID lessonId, Collection<FailedWritingCriterion> failedCriteria) {
        create(userId, lessonId, failedCriteria, speakingLimit, LearningSkill.SPEAKING, SPEAKING_TRIGGER);
    }

    private void create(UUID userId, UUID lessonId, Collection<FailedWritingCriterion> failedCriteria, int maxReviews,
                        LearningSkill skill, String triggerKind) {
        if (lessonId == null || maxReviews <= 0 || failedCriteria.isEmpty()) return;
        Set<UUID> pending = reviews.findPending(userId).stream().map(review -> review.knowledgePointId())
                .collect(Collectors.toSet());
        List<UUID> pointIds = candidatePoints(failedCriteria, pending);
        if (pointIds.isEmpty()) return;
        Set<UUID> excluded = new HashSet<>(attempts.revealedPackageIds(userId));
        excluded.addAll(reviews.assignedPackageIds(userId));
        Map<UUID, Integer> available = content.practiceSetAvailability(pointIds,
                excluded.stream().sorted(Comparator.comparing(UUID::toString)).toList(), MIN_SET_QUESTIONS);
        List<FailedWritingCriterion> selected = rule.select(failedCriteria, pending,
                available == null ? Map.of() : available, maxReviews);
        reviews.insertCriterionPending(userId, lessonId, skill, triggerKind, selected);
    }

    /** The points a review of these criteria could practise: their own and those of their errors, minus the waiting ones. */
    private static List<UUID> candidatePoints(Collection<FailedWritingCriterion> failedCriteria, Set<UUID> pending) {
        return failedCriteria.stream()
                .flatMap(criterion -> java.util.stream.Stream.concat(criterion.reviewPoints().stream(),
                        java.util.stream.Stream.of(criterion.knowledgePointId())))
                .filter(pointId -> !pending.contains(pointId)).distinct()
                .sorted(Comparator.comparing(UUID::toString)).toList();
    }
}
