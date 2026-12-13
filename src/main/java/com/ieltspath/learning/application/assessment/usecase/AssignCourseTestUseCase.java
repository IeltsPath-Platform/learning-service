package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.shared.port.TestPackageContent;
import com.ieltspath.learning.application.assessment.result.TestAssignmentResult;
import com.ieltspath.learning.application.curriculum.service.CourseMilestones;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.TestPackage;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.service.TransactionOutcomes;
import com.ieltspath.learning.domain.assessment.aggregate.CourseTestAssignment;
import com.ieltspath.learning.domain.assessment.repository.CourseOutcomeRepository;
import com.ieltspath.learning.domain.assessment.repository.CourseTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.vo.CourseOutcome;
import com.ieltspath.learning.domain.curriculum.repository.CourseProgressRepository;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.practice.service.PackageRotation;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;

@Service
public class AssignCourseTestUseCase {
    private final LearnerLock lock;
    private final RefreshLearningTopicsUseCase refreshTopics;
    private final CourseProgressRepository progress;
    private final CourseTestAssignmentRepository assignments;
    private final TestPackageContent content;
    private final CourseOutcomeRepository outcomes;
    private final CourseMilestones milestones;
    private final TransactionTemplate transaction;

    public AssignCourseTestUseCase(LearnerLock lock, RefreshLearningTopicsUseCase refreshTopics,
                                   CourseProgressRepository progress, CourseTestAssignmentRepository assignments,
                                   TestPackageContent content, CourseOutcomeRepository outcomes,
                                   CourseMilestones milestones, PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.outcomes = outcomes;
        this.milestones = milestones;
        this.lock = lock;
        this.refreshTopics = refreshTopics;
        this.progress = progress;
        this.assignments = assignments;
        this.content = content;
    }

    /**
     * Content is read before the learner's lock and transaction open: the topic order first, then, only when the gates
     * let the learner through, the milestone count (when none is kept yet) and the test packages, which also move an
     * open code to the version published now. Each read runs between two passes of the rules, so a gate error still comes before any read it did not need.
     */
    public TestAssignmentResult execute(UUID userId, UUID courseId) {
        var sequence = refreshTopics.fetchSequence();
        Integer milestoneCount = null;
        List<TestPackage> packages = null;
        while (true) {
            Integer count = milestoneCount;
            List<TestPackage> loaded = packages;
            Step step = TransactionOutcomes.commitingRequestErrors(transaction,
                    () -> assign(userId, courseId, sequence, count, loaded));
            if (step.result() != null) return step.result();
            if (step.needMilestones()) milestoneCount = content.getPracticeTestMilestones(courseId).size();
            if (step.needPackages()) packages = content.getCourseTestPackages(courseId);
        }
    }

    /** The assignment, or what must be read from Content before the rules run again. */
    private record Step(TestAssignmentResult result, boolean needMilestones, boolean needPackages) {}

    private Step assign(UUID userId, UUID courseId, List<LearningContentClient.Topic> sequence,
                        Integer milestoneCount, List<TestPackage> packages) {
        lock.lock(userId);
        List<com.ieltspath.learning.application.curriculum.result.TopicResult> topics = refreshTopics.apply(userId, sequence);
        var courseTopics = topics.stream().filter(topic -> topic.course() != null
                && topic.course().courseId().equals(courseId)).toList();
        if (courseTopics.isEmpty()) {
            throw new LearningRequestException(404, "COURSE_NOT_FOUND", "Không tìm thấy khóa học.");
        }
        var course = courseTopics.getFirst().course();
        if (!courseTopics.getFirst().hasCourseTest()) {
            throw new LearningRequestException(409, "NO_COURSE_TEST", "Khóa học này không có bài kiểm tra cuối khóa.");
        }
        // Every topic test taken opens the course test; the scores do not matter and neither do pending reviews.
        if (courseTopics.stream().anyMatch(topic -> topic.status() != TopicStatus.PASSED
                && topic.status() != TopicStatus.COMPLETED)) {
            throw new LearningRequestException(403, "COURSE_TEST_LOCKED", "Vui lòng hoàn thành tất cả các chủ đề trong khóa học trước.");
        }
        var courseProgress = progress.findAll(userId).get(courseId);
        if (courseProgress != null && courseProgress.passedAt() != null) {
            throw new LearningRequestException(409, "COURSE_ALREADY_PASSED", "Bạn đã hoàn thành đạt yêu cầu khóa học này.");
        }
        // A retest follows the supplementary work: the reviews of the last course test must be finished first.
        if (outcomes.find(userId, courseId).filter(outcome -> !outcome.retestReady()
                && outcome.status() == CourseOutcome.Status.REMEDIATION).isPresent()) {
            throw new LearningRequestException(409, "REMEDIATION_REQUIRED",
                    "Vui lòng hoàn thành các bài ôn tập bổ sung từ bài kiểm tra khóa học trước khi thi lại.");
        }
        // The result of this test is applied by an event that cannot ask Content for the milestones, so a count must be
        // kept by now, including for a test that was assigned before counts were kept.
        if (!milestones.isKnown(courseId)) {
            if (milestoneCount == null) return new Step(null, true, false);
            milestones.remember(courseId, milestoneCount);
        }
        var open = assignments.findOpen(userId, courseId);
        if (packages == null) return new Step(null, false, true);
        if (open.isPresent()) return new Step(result(current(open.get(), packages)), false, false);
        TestPackage chosen = choose(userId, courseId, packages);
        CourseTestAssignment assignment = CourseTestAssignment.assign(UUID.randomUUID(), userId, courseId,
                chosen.packageId(), chosen.packageVersionId());
        assignments.save(assignment);
        return new Step(result(assignment), false, false);
    }

    private CourseTestAssignment current(CourseTestAssignment open, List<TestPackage> packages) {
        var same = packages.stream().filter(pkg -> pkg.packageId().equals(open.packageId())).findFirst();
        if (same.isPresent() && same.get().packageVersionId().equals(open.packageVersionId())) return open;
        TestPackage next = same.orElseGet(() -> choose(open.userId(), open.courseId(), packages));
        open.repoint(next.packageId(), next.packageVersionId());
        assignments.repoint(open);
        return open;
    }

    private TestPackage choose(UUID userId, UUID courseId, List<TestPackage> packages) {
        UUID chosenId = PackageRotation.leastRecentlyUsed(packages.stream()
                        .map(pkg -> new PackageRotation.Candidate(pkg.packageId(), pkg.code())).toList(),
                        assignments.lastConsumedAt(userId, courseId))
                .orElseThrow(() -> new LearningRequestException(409, "TEST_UNAVAILABLE",
                        "Hiện chưa có đề kiểm tra cuối khóa nào được xuất bản."));
        return packages.stream().filter(pkg -> pkg.packageId().equals(chosenId)).findFirst().orElseThrow();
    }

    private static TestAssignmentResult result(CourseTestAssignment assignment) {
        return new TestAssignmentResult(assignment.id(), assignment.packageId(), assignment.packageVersionId());
    }
}
