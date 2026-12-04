package com.ieltspath.learning.application.service;

import com.ieltspath.learning.application.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.application.port.LearningContentClient;
import com.ieltspath.learning.domain.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.repository.LessonPracticePassRepository;
import com.ieltspath.learning.domain.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.service.PracticeClearance.Clearance;
import com.ieltspath.learning.domain.service.PracticeClearance;
import com.ieltspath.learning.domain.vo.LearningSkill;
import com.ieltspath.learning.domain.vo.PendingReview;
import com.ieltspath.learning.domain.vo.PracticePassReason;
import com.ieltspath.learning.domain.vo.PracticeReviewState;
import com.ieltspath.learning.domain.vo.PracticeStatus;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

@Component
public class PracticeProgress {
    private final LearningContentClient content;
    private final LessonProgressRepository lessons;
    private final PracticeAttemptRepository attempts;
    private final ReviewItemRepository reviews;
    private final LessonPracticePassRepository passes;
    private final PracticeClearance rule = new PracticeClearance();

    public PracticeProgress(LearningContentClient content, LessonProgressRepository lessons,
                            PracticeAttemptRepository attempts, ReviewItemRepository reviews,
                            LessonPracticePassRepository passes) {
        this.content = content;
        this.lessons = lessons;
        this.attempts = attempts;
        this.reviews = reviews;
        this.passes = passes;
    }

    public record TopicState(Map<UUID, Clearance> clearances, List<PendingReview> pendingReviews) {}

    public TopicState forTopic(UUID userId, UUID topicId, Map<UUID, Boolean> completed) {
        return forTopic(userId, topicId, completed, content.topicPracticeSets(topicId));
    }

    /** The caller supplies the topic practice catalog it loaded before opening its transaction. */
    public TopicState forTopic(UUID userId, UUID topicId, Map<UUID, Boolean> completed,
                               LearningContentClient.TopicPracticeSets catalog) {
        Map<UUID, List<LessonPracticeSet>> sets = new HashMap<>();
        if (catalog != null) for (var lesson : catalog.lessons()) {
            sets.put(lesson.lessonId(), lesson.practiceSets());
        }
        for (UUID lessonId : completed.keySet()) sets.putIfAbsent(lessonId, List.of());
        var snapshot = reviews.findForTopic(userId, sets.keySet());
        var packageIds = sets.values().stream().flatMap(List::stream).map(LessonPracticeSet::packageId).toList();
        var topicAttempts = attempts.findForTopic(userId, sets.keySet(), packageIds);
        return new TopicState(derive(userId, completed, sets, topicAttempts.firstPasses(),
                topicAttempts.revealedPackageIds(), snapshot.practice()), snapshot.pending());
    }

    public Clearance forLesson(UUID userId, UUID lessonId, boolean completed, List<LessonPracticeSet> sets) {
        var facts = attempts.findForTopic(userId, List.of(lessonId),
                sets.stream().map(LessonPracticeSet::packageId).toList());
        return derive(userId, Map.of(lessonId, completed), Map.of(lessonId, sets),
                facts.firstPasses(), facts.revealedPackageIds(),
                reviews.findPracticeByLessons(userId, List.of(lessonId))).get(lessonId);
    }

    /** The practice sets of a lesson, from Content; read before a transaction opens, then passed to the overload. */
    public List<LessonPracticeSet> lessonSets(UUID lessonId) {
        var sets = content.lessonPracticeSets(lessonId);
        return sets == null ? List.of() : sets;
    }

    /** The caller holds the learner lock. Only write paths invoke this method. */
    public void refreshPassForLesson(UUID userId, UUID lessonId) {
        var sets = content.lessonPracticeSets(lessonId);
        refreshPassForLesson(userId, lessonId, sets == null ? List.of() : sets);
    }

    /** The caller supplies the lesson practice catalog loaded before taking the learner lock. */
    public void refreshPassForLesson(UUID userId, UUID lessonId, List<LessonPracticeSet> sets) {
        boolean completed = lessons.find(userId, lessonId).map(LessonAccess::completed).orElse(false);
        Clearance state = forLesson(userId, lessonId, completed, sets == null ? List.of() : sets);
        persistPassed(userId, Map.of(lessonId, state));
    }

    /** The caller holds the learner lock. Stored rows are never overwritten. */
    public void persistPassed(UUID userId, Map<UUID, Clearance> states) {
        Map<UUID, PracticePassReason> newlyPassed = new HashMap<>();
        states.forEach((id, state) -> {
            // The soft reason is derived on every read: storing it would make it sticky and break a rollback.
            if (state.status() == PracticeStatus.PASSED && state.reason() != PracticePassReason.ATTEMPT_NOT_BLOCKED) {
                newlyPassed.put(id, state.reason());
            }
        });
        passes.insertIfAbsent(userId, newlyPassed);
    }

    private Map<UUID, Clearance> derive(UUID userId, Map<UUID, Boolean> completed,
                                        Map<UUID, List<LessonPracticeSet>> sets,
                                        List<PracticeAttemptRepository.FirstPass> firstPasses, Set<UUID> revealed,
                                        List<PracticeReviewState> allReviews) {
        Map<UUID, PracticePassReason> stored = passes.findByLessons(userId, sets.keySet());
        Map<UUID, List<PracticeClearance.AttemptFact>> attemptFacts = new HashMap<>();
        for (var pass : firstPasses) {
            attemptFacts.computeIfAbsent(pass.lessonId(), ignored -> new ArrayList<>())
                    .add(new PracticeClearance.AttemptFact(pass.packageId(), pass.passed(), true, pass.passedSkills()));
        }
        Map<UUID, List<PracticeClearance.ReviewFact>> reviewFacts = new HashMap<>();
        for (PracticeReviewState review : allReviews) {
            reviewFacts.computeIfAbsent(review.lessonId(), ignored -> new ArrayList<>())
                    .add(new PracticeClearance.ReviewFact(review.status(), review.skill(), review.blocking(),
                            review.unblocked()));
        }
        Map<UUID, Clearance> result = new HashMap<>();
        for (var entry : sets.entrySet()) {
            UUID lessonId = entry.getKey();
            Map<UUID, Set<LearningSkill>> packages = new HashMap<>();
            entry.getValue().forEach(set -> packages.put(set.packageId(), set.skills()));
            result.put(lessonId, rule.derive(completed.getOrDefault(lessonId, false), packages,
                    attemptFacts.getOrDefault(lessonId, List.of()), revealed,
                    reviewFacts.getOrDefault(lessonId, List.of()), stored.get(lessonId)));
        }
        return result;
    }
}
