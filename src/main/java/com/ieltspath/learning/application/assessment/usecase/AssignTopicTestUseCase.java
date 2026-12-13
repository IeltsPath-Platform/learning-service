package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.shared.port.TestPackageContent;
import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.assessment.result.TestAssignmentResult;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.TestPackage;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.service.TransactionOutcomes;
import com.ieltspath.learning.domain.assessment.aggregate.TopicTestAssignment;
import com.ieltspath.learning.domain.assessment.repository.TopicTestAssignmentRepository;
import com.ieltspath.learning.domain.curriculum.aggregate.LessonProgress;
import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.curriculum.service.LessonAccessGate;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.practice.service.PackageRotation;
import com.ieltspath.learning.domain.practice.vo.PracticeStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Gives the learner one final-test code for the current topic. A code is used once: after its attempt is consumed
 * the next assignment takes a package not used yet, or the one used longest ago when all have been used. An open
 * code moves with its package: to the new version when it is published again, to another package when it is withdrawn.
 */
@Service
public class AssignTopicTestUseCase {
    private final CurriculumContent curriculumContent;
    private final PracticeContent practiceContent;
    private final TestPackageContent testContent;
    private final LearnerLock lock;
    private final LearnerCurriculumRepository curricula;
    private final LessonProgressRepository lessons;
    private final TopicTestAssignmentRepository assignments;
    private final RefreshLearningTopicsUseCase refreshTopics;
    private final PracticeProgress practice;
    private final TransactionTemplate transaction;

    public AssignTopicTestUseCase(CurriculumContent curriculumContent, PracticeContent practiceContent, TestPackageContent testContent, LearnerLock lock,
                                  LearnerCurriculumRepository curricula, LessonProgressRepository lessons,
                                  TopicTestAssignmentRepository assignments,
                                  RefreshLearningTopicsUseCase refreshTopics, PracticeProgress practice,
                                  PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.curriculumContent = curriculumContent;
        this.practiceContent = practiceContent;
        this.testContent = testContent;
        this.lock = lock;
        this.curricula = curricula;
        this.lessons = lessons;
        this.assignments = assignments;
        this.refreshTopics = refreshTopics;
        this.practice = practice;
    }

    /**
     * Content is read before the learner's lock and transaction open: the topic order when the topic is not yet in the
     * curriculum, the topic's lessons and practice sets, and (only once the gates let the learner through) the test
     * packages. The rules then run under the lock. A request error still commits what the gate stored.
     */
    public TestAssignmentResult execute(UUID userId, UUID topicId) {
        var known = curricula.find(userId).topic(topicId);
        List<LearningContentClient.Topic> sequence = known.isEmpty() || known.get().skills().isEmpty()
                ? refreshTopics.fetchSequence() : null;
        var topicLessons = curriculumContent.getTopicLessons(topicId);
        var catalog = practiceContent.topicPracticeSets(topicId);
        List<TestPackage> packages = null;
        while (true) {
            List<TestPackage> loaded = packages;
            Step step = TransactionOutcomes.commitingRequestErrors(transaction,
                    () -> assign(userId, topicId, sequence, topicLessons, catalog, loaded));
            if (step.result() != null) return step.result();
            packages = testContent.getTopicTestPackages(topicId);
        }
    }

    /** Either the assignment, or {@code null} meaning the packages must be read from Content first. */
    private record Step(TestAssignmentResult result) {}

    private Step assign(UUID userId, UUID topicId, List<LearningContentClient.Topic> sequence,
                        List<LearningContentClient.LessonSummary> topicLessons,
                        LearningContentClient.TopicPracticeSets catalog, List<TestPackage> packages) {
        lock.lock(userId);
        var curriculum = curricula.find(userId);
        var topic = curriculum.topic(topicId);
        if (topic.isEmpty() || topic.get().skills().isEmpty()) {
            if (sequence != null) refreshTopics.apply(userId, sequence); else refreshTopics.execute(userId);
            curriculum = curricula.find(userId);
            topic = curriculum.topic(topicId);
        }
        if (topic.isPresent() && !topic.get().hasTopicTest()) {
            throw new LearningRequestException(409, "NO_TOPIC_TEST", "Chủ đề này không có bài kiểm tra cuối chủ đề.");
        }
        Set<LearningSkill> skills = topic.map(TopicProgress::skills).orElse(Set.of());
        Map<UUID, LessonProgress> done = lessons.findByTopic(userId, topicId);
        Map<UUID, Boolean> completed = new HashMap<>();
        for (var lesson : topicLessons) {
            LessonProgress progress = done.get(lesson.lessonId());
            completed.put(lesson.lessonId(), progress != null && progress.isCompleted());
        }
        var topicPractice = practice.forTopic(userId, topicId, completed, catalog);
        var pending = LessonAccessGate.blocking(topicPractice.pendingReviews(), skills);
        if (!pending.isEmpty()) throw new LearningGateException("REVIEW_REQUIRED", pending);
        var practiceStates = topicPractice.clearances();
        practice.persistPassed(userId, practiceStates);
        List<UUID> missing = topicLessons.stream().map(LearningContentClient.LessonSummary::lessonId)
                .filter(id -> practiceStates.get(id).status() == PracticeStatus.REQUIRED).toList();
        if (!missing.isEmpty()) {
            throw new LearningRequestException(409, "PRACTICE_REQUIRED", "Vui lòng hoàn thành phần luyện tập của các bài học này trước.",
                    null, missing);
        }
        TopicStatus status = curriculum.status(topicId);
        // A topic tested below 70% can be tested again; the first test already counted as its mid-course score.
        if ((status != TopicStatus.IN_PROGRESS && status != TopicStatus.COMPLETED) || topicLessons.isEmpty()
                || completed.values().stream().anyMatch(value -> !value)) {
            throw new LearningRequestException(403, "TEST_LOCKED", "Vui lòng hoàn thành các bài học trong chủ đề trước.");
        }
        var open = assignments.findOpen(userId, topicId);
        if (packages == null) return new Step(null);
        if (open.isPresent()) return new Step(result(current(open.get(), packages)));
        TestPackage chosen = choose(userId, topicId, packages);
        TopicTestAssignment assignment = TopicTestAssignment.assign(UUID.randomUUID(), userId, topicId,
                chosen.packageId(), chosen.packageVersionId());
        assignments.save(assignment);
        return new Step(result(assignment));
    }

    private TopicTestAssignment current(TopicTestAssignment open, List<TestPackage> packages) {
        var same = packages.stream().filter(p -> p.packageId().equals(open.packageId())).findFirst();
        if (same.isPresent() && same.get().packageVersionId().equals(open.packageVersionId())) return open;
        TestPackage next = same.orElseGet(() -> choose(open.userId(), open.topicId(), packages));
        open.repoint(next.packageId(), next.packageVersionId());
        assignments.repoint(open);
        return open;
    }

    private TestPackage choose(UUID userId, UUID topicId, List<TestPackage> packages) {
        UUID chosenId = PackageRotation.leastRecentlyUsed(packages.stream()
                        .map(p -> new PackageRotation.Candidate(p.packageId(), p.code())).toList(),
                        assignments.lastConsumedAt(userId, topicId))
                .orElseThrow(() -> new LearningRequestException(409, "TEST_UNAVAILABLE",
                        "Hiện chưa có đề kiểm tra chủ đề nào được xuất bản."));
        return packages.stream().filter(p -> p.packageId().equals(chosenId)).findFirst().orElseThrow();
    }

    private static TestAssignmentResult result(TopicTestAssignment assignment) {
        return new TestAssignmentResult(assignment.id(), assignment.packageId(), assignment.packageVersionId());
    }
}
