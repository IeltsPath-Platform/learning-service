package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.curriculum.result.TopicLessonsResult;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.service.PaywallGate;
import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.curriculum.service.LessonAccessGate;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.practice.vo.PracticeStatus;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** A topic's lessons in order with their status, and whether its final test can be taken. */
@Service
public class GetTopicLessonsUseCase {
    private final CurriculumContent content;
    private final PracticeContent practiceContent;
    private final LessonAccess access;
    private final LessonProgressRepository lessons;
    private final PracticeProgress practice;
    private final PaywallGate paywall;
    private final TransactionTemplate transaction;

    public GetTopicLessonsUseCase(CurriculumContent content, PracticeContent practiceContent, LessonAccess access,
                                  LessonProgressRepository lessons,
                                  PracticeProgress practice, PaywallGate paywall,
                                  PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.content = content;
        this.practiceContent = practiceContent;
        this.access = access;
        this.lessons = lessons;
        this.practice = practice;
        this.paywall = paywall;
    }

    /**
     * Content is read with no transaction open: the topic order (only when the topic is not in the curriculum yet), the
     * topic's lessons and the free course ids first, then the topic's Practice sets once the topic is known to be
     * reachable (a locked topic is previewed without them). The rules run in a short transaction in between.
     */
    public TopicLessonsResult execute(UUID userId, UUID topicId) {
        var sequence = access.sequenceForTopic(userId, topicId);
        var ordered = LessonAccess.orderedLessons(content.getTopicLessons(topicId));
        Set<UUID> freeCourses = ordered.stream().anyMatch(lesson -> lesson.courseId() != null)
                ? content.getFreeCourseIds() : Set.of();
        LearningContentClient.TopicPracticeSets catalog = null;
        boolean catalogRead = false;
        while (true) {
            var readCatalog = catalog;
            boolean haveCatalog = catalogRead;
            Optional<TopicLessonsResult> listed = transaction.execute(status ->
                    list(userId, topicId, sequence, ordered, freeCourses, readCatalog, haveCatalog));
            if (listed.isPresent()) return listed.get();
            catalog = practiceContent.topicPracticeSets(topicId);
            catalogRead = true;
        }
    }

    private Optional<TopicLessonsResult> list(UUID userId, UUID topicId, List<LearningContentClient.Topic> sequence,
                                              List<LearningContentClient.LessonSummary> ordered,
                                              Set<UUID> freeCourses, LearningContentClient.TopicPracticeSets catalog,
                                              boolean catalogRead) {
        var topic = access.topic(userId, topicId, sequence);
        TopicStatus topicStatus = access.status(userId, topicId);
        if (topicStatus == TopicStatus.LOCKED) return Optional.of(lockedPreview(userId, topicId, topic, ordered, freeCourses));
        if (!catalogRead) return Optional.empty();
        var progress = lessons.findByTopic(userId, topicId);
        var paywallRequest = paywall.forLearner(userId, freeCourses);
        Map<UUID, Boolean> completedByLesson = new HashMap<>();
        for (var lesson : ordered) completedByLesson.put(lesson.lessonId(),
                LessonAccess.completed(progress.get(lesson.lessonId())));
        var topicPractice = practice.forTopic(userId, topicId, completedByLesson, catalog);
        var practiceStates = topicPractice.clearances();
        // A lesson opens once every earlier lesson is completed and its Practice passed. The topic test only needs
        // the lessons completed here; its own Practice and review checks follow below.
        boolean previousComplete = true;
        boolean previousOpen = true;
        List<UUID> previousIds = new ArrayList<>();
        List<TopicLessonsResult.LessonSummary> summaries = new ArrayList<>();
        for (var lesson : ordered) {
            boolean completed = LessonAccess.completed(progress.get(lesson.lessonId()));
            var clearance = practiceStates.get(lesson.lessonId());
            // A pending review that blocks this lesson keeps it locked in the list as well, so the list never offers
            // a lesson that opening would refuse. A completed lesson stays open for reading.
            var blockedBy = completed ? List.<PendingReview>of()
                    : LessonAccessGate.blocking(topicPractice.pendingReviews(), topic.skills(), Set.copyOf(previousIds));
            UUID blockingReviewId = blockedBy.isEmpty() ? null : blockedBy.get(0).reviewId();
            String status = completed ? "COMPLETED" : previousOpen && blockedBy.isEmpty() ? "AVAILABLE" : "LOCKED";
            boolean paywalled = !paywallRequest.lessonOpen(lesson, progress.get(lesson.lessonId()));
            summaries.add(new TopicLessonsResult.LessonSummary(lesson.lessonId(), lesson.code(), lesson.title(),
                    lesson.sortOrder(), status, clearance.status(), clearance.reason(), lesson.estimatedMinutes(),
                    blockingReviewId, paywalled,
                    paywallRequest.freePreview(lesson.courseId(), lesson.skillPosition())));
            previousIds.add(lesson.lessonId());
            previousComplete &= completed;
            previousOpen &= completed && clearance.status() == PracticeStatus.PASSED;
        }
        boolean hasPendingReview = !LessonAccessGate.blocking(topicPractice.pendingReviews(), topic.skills()).isEmpty();
        boolean practicePassed = practiceStates.values().stream()
                .allMatch(state -> state.status() == PracticeStatus.PASSED);
        String testStatus = !topic.hasTopicTest() ? "NONE" : topicStatus == TopicStatus.PASSED ? "PASSED"
                : previousComplete && practicePassed && !hasPendingReview ? "AVAILABLE" : "LOCKED";
        return Optional.of(new TopicLessonsResult(topicId, List.copyOf(summaries), testStatus,
                topic.skill(), topic.hasTopicTest(), topic.skills()));
    }

    /**
     * A topic the learner has not reached: its lessons are listed so the course can be read ahead, every one closed.
     * Nothing is read from the learner's progress, and opening a lesson still stops at the topic gate.
     */
    private TopicLessonsResult lockedPreview(UUID userId, UUID topicId, TopicProgress topic,
                                             List<LearningContentClient.LessonSummary> ordered,
                                             Set<UUID> freeCourses) {
        var paywallRequest = paywall.forLearner(userId, freeCourses);
        List<TopicLessonsResult.LessonSummary> summaries = new ArrayList<>();
        for (var lesson : ordered) {
            boolean paywalled = !paywallRequest.lessonOpen(lesson, null);
            summaries.add(new TopicLessonsResult.LessonSummary(lesson.lessonId(), lesson.code(), lesson.title(),
                    lesson.sortOrder(), "LOCKED", PracticeStatus.LOCKED, null, lesson.estimatedMinutes(), null,
                    paywalled, paywallRequest.freePreview(lesson.courseId(), lesson.skillPosition())));
        }
        return new TopicLessonsResult(topicId, List.copyOf(summaries), topic.hasTopicTest() ? "LOCKED" : "NONE",
                topic.skill(), topic.hasTopicTest(), topic.skills());
    }
}
