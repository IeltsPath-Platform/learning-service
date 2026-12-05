package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.curriculum.result.CourseResult;
import com.ieltspath.learning.application.curriculum.result.TopicResult;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.curriculum.aggregate.CourseProgress;
import com.ieltspath.learning.domain.curriculum.entity.LearnerCourseUnlock;
import com.ieltspath.learning.domain.curriculum.repository.CourseProgressRepository;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCourseUnlockRepository;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ListCoursesUseCase {
    private final LearnerLock lock;
    private final RefreshLearningTopicsUseCase refreshTopics;
    private final LearnerCurriculumRepository curricula;
    private final CourseProgressRepository courseProgress;
    private final LearnerPlacementRepository placements;
    private final LessonProgressRepository lessonProgress;
    private final LearnerCourseUnlockRepository unlocks;
    private final ReconcilePendingCourseUnlocks reconciler;
    private final AccessClient access;
    private final CurriculumContent content;
    private final TransactionTemplate transaction;

    public ListCoursesUseCase(LearnerLock lock, RefreshLearningTopicsUseCase refreshTopics,
                              LearnerCurriculumRepository curricula, CourseProgressRepository courseProgress,
                              LearnerPlacementRepository placements, LessonProgressRepository lessonProgress,
                              LearnerCourseUnlockRepository unlocks, ReconcilePendingCourseUnlocks reconciler,
                              AccessClient access, CurriculumContent content,
                              PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.refreshTopics = refreshTopics;
        this.curricula = curricula;
        this.courseProgress = courseProgress;
        this.placements = placements;
        this.lessonProgress = lessonProgress;
        this.unlocks = unlocks;
        this.reconciler = reconciler;
        this.access = access;
        this.content = content;
    }

    /**
     * Everything that asks another service happens first, with no transaction and no lock: the debits still owed to Access,
     * the topic order and the free courses from Content, and the plan from Access. The database work that follows is one
     * short transaction under the learner lock.
     */
    public List<CourseResult> execute(UUID userId) {
        reconciler.reconcile(userId);
        var sequence = refreshTopics.fetchSequence();
        boolean premiumAccess = premium();
        Set<UUID> freeCourses = Set.copyOf(content.getFreeCourseIds());
        return transaction.execute(status -> list(userId, sequence, premiumAccess, freeCourses));
    }

    private boolean premium() {
        try {
            return access.premium();
        } catch (AccessUnavailableException exception) {
            return false;
        }
    }

    private List<CourseResult> list(UUID userId, List<LearningContentClient.Topic> sequence, boolean premiumAccess,
                                    Set<UUID> freeCourses) {
        lock.lock(userId);
        List<TopicResult> refreshed = refreshTopics.apply(userId, sequence);
        Map<UUID, TopicResult.Course> courses = new LinkedHashMap<>();
        Map<UUID, Boolean> courseHasTest = new LinkedHashMap<>();
        for (TopicResult topic : refreshed) {
            TopicResult.Course course = topic.course();
            if (course == null) continue;
            courses.putIfAbsent(course.courseId(), course);
            courseHasTest.putIfAbsent(course.courseId(), topic.hasCourseTest());
        }
        var curriculum = curricula.find(userId);
        var topics = curriculum.topics();
        var statuses = curriculum.statuses();
        Map<UUID, Integer> total = new LinkedHashMap<>();
        Map<UUID, Integer> passed = new LinkedHashMap<>();
        Map<UUID, Integer> completedLessons = new LinkedHashMap<>();
        Map<UUID, Integer> totalLessons = new LinkedHashMap<>();
        Map<UUID, Instant> lastStudied = new LinkedHashMap<>();
        Map<UUID, Instant> studiedTopics = lessonProgress.lastStudiedByTopic(userId);
        for (TopicResult topic : refreshed) {
            if (topic.course() == null) continue;
            completedLessons.merge(topic.course().courseId(), topic.completedLessonCount(), Integer::sum);
            totalLessons.merge(topic.course().courseId(), topic.totalLessonCount(), Integer::sum);
            Instant studied = studiedTopics.get(topic.topicId());
            if (studied != null) lastStudied.merge(topic.course().courseId(), studied, (a, b) -> a.isAfter(b) ? a : b);
        }
        for (var topic : topics) {
            if (topic.courseId() == null || topic.sequenceOrder() == null) continue;
            total.merge(topic.courseId(), 1, Integer::sum);
            // A topic tested below 70% is done too: it no longer holds back the next topic or the course test.
            var status = statuses.get(topic.topicId());
            if (status == TopicStatus.PASSED || status == TopicStatus.COMPLETED) {
                passed.merge(topic.courseId(), 1, Integer::sum);
            }
        }
        Map<UUID, CourseProgress> completed = courseProgress.findAll(userId);
        var placement = placements.find(userId).map(value -> value.band().value()).orElse(null);
        UUID recommended = recommended(courses, placement);
        return courses.values().stream().sorted(Comparator.comparing(TopicResult.Course::bandLevel))
                .map(course -> {
                    int topicCount = total.getOrDefault(course.courseId(), 0);
                    int passedCount = passed.getOrDefault(course.courseId(), 0);
                    CourseProgress progress = completed.get(course.courseId());
                    boolean hasTest = courseHasTest.getOrDefault(course.courseId(), false);
                    String testStatus = !hasTest ? "NONE"
                            : progress != null && progress.passedAt() != null ? "PASSED"
                            : passedCount < topicCount ? "LOCKED" : "AVAILABLE";
                    var owned = unlocks.findActive(userId, course.courseId());
                    boolean comboUnlocked = owned.stream().anyMatch(LearnerCourseUnlock::combo);
                    java.util.Set<com.ieltspath.learning.domain.shared.vo.LearningSkill> unlockedSkills =
                            new java.util.HashSet<>();
                    owned.stream().map(LearnerCourseUnlock::skill).filter(java.util.Objects::nonNull)
                            .forEach(unlockedSkills::add);
                    if (comboUnlocked) unlockedSkills.addAll(course.availableSkills());
                    int paidForSkills = owned.stream().filter(item -> item.skill() != null)
                            .mapToInt(LearnerCourseUnlock::pointCost).sum();
                    Integer comboPayable = null;
                    if (comboUnlocked) {
                        comboPayable = 0;
                    } else if (course.comboUnlockPoints() != null) {
                        comboPayable = Math.max(0, course.comboUnlockPoints() - paidForSkills);
                    }
                    return new CourseResult(course.courseId(), course.code(), course.name(), course.bandLevel(), topicCount,
                            passedCount, course.courseId().equals(recommended), testStatus,
                            progress == null ? null : progress.passedAt(),
                            completedLessons.getOrDefault(course.courseId(), 0),
                            totalLessons.getOrDefault(course.courseId(), 0), lastStudied.get(course.courseId()),
                            course.coverImageUrl(), course.description(), course.skillUnlockPoints(),
                            course.comboUnlockPoints(), unlockedSkills, comboUnlocked, comboPayable,
                            course.availableSkills(), premiumAccess, freeCourses.contains(course.courseId()),
                            course.bannerImageUrl());
                }).toList();
    }

    private static UUID recommended(Map<UUID, TopicResult.Course> courses, BigDecimal placement) {
        if (placement == null || courses.isEmpty()) return null;
        return courses.values().stream().sorted(Comparator.comparing(TopicResult.Course::bandLevel))
                .filter(course -> course.bandLevel().compareTo(placement) >= 0)
                .findFirst().or(() -> courses.values().stream()
                        .max(Comparator.comparing(TopicResult.Course::bandLevel)))
                .map(TopicResult.Course::courseId).orElse(null);
    }

}
