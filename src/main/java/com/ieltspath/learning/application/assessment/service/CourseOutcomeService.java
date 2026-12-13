package com.ieltspath.learning.application.assessment.service;

import com.ieltspath.learning.application.assessment.port.CourseScoreData;
import com.ieltspath.learning.domain.assessment.repository.CourseOutcomeRepository;
import com.ieltspath.learning.domain.assessment.repository.CourseScoreConfigRepository;
import com.ieltspath.learning.domain.assessment.vo.CourseOutcome;
import com.ieltspath.learning.domain.assessment.vo.CourseScoreConfig;
import com.ieltspath.learning.domain.curriculum.aggregate.CourseProgress;
import com.ieltspath.learning.domain.curriculum.repository.CourseProgressRepository;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.staff.repository.RemediationFlagRepository;
import com.ieltspath.learning.domain.staff.vo.RemediationFlag;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.ieltspath.learning.application.curriculum.service.CourseMilestones;
import com.ieltspath.learning.application.gamification.service.BadgeService;

/**
 * What a finished topic or course test means for the learner's course: the mid-course remediation flag after a weak
 * first topic test, and the decision (pass, or remediation then retest) after a course test. It runs inside the
 * transaction that applied the result, after the blocking reviews of the wrong knowledge points exist.
 */
@Service
public class CourseOutcomeService {
    private static final int TOP_ERRORS = 5;

    private final CourseScoreConfigRepository configs;
    private final CourseScoreService scores;
    private final CourseScoreData data;
    private final CourseOutcomeRepository outcomes;
    private final RemediationFlagRepository flags;
    private final ReviewItemRepository reviews;
    private final LearnerCurriculumRepository curricula;
    private final CourseProgressRepository courseProgress;
    private final BadgeService badges;
    private final CourseMilestones milestones;
    private final Clock clock = Clock.systemUTC();

    public CourseOutcomeService(CourseScoreConfigRepository configs, CourseScoreService scores, CourseScoreData data,
                                CourseOutcomeRepository outcomes, RemediationFlagRepository flags,
                                ReviewItemRepository reviews, LearnerCurriculumRepository curricula,
                                CourseProgressRepository courseProgress, BadgeService badges,
                                CourseMilestones milestones) {
        this.badges = badges;
        this.milestones = milestones;
        this.configs = configs;
        this.scores = scores;
        this.data = data;
        this.outcomes = outcomes;
        this.flags = flags;
        this.reviews = reviews;
        this.curricula = curricula;
        this.courseProgress = courseProgress;
    }

    /** The first test of a topic below the configured line asks for supplementary work; later tests do not. */
    public void afterTopicTest(UUID userId, UUID topicId, UUID attemptId, double percent, boolean firstTest,
                               Set<UUID> wrongKnowledgePoints) {
        // Called once per recorded topic test, so any topic test the learner takes earns the first-test badge.
        badges.onTopicTest(userId);
        if (!firstTest) return;
        UUID courseId = curricula.find(userId).topic(topicId).map(topic -> topic.courseId()).orElse(null);
        if (courseId == null) return;
        CourseScoreConfig config = configs.effective(courseId);
        if (BigDecimal.valueOf(percent).compareTo(config.midRemediationBelow().movePointRight(2)) >= 0) return;
        flags.insert(new RemediationFlag(UUID.randomUUID(), userId, courseId, topicId,
                RemediationFlag.Kind.MID_COURSE, attemptId, blockingReviewsOf(userId, wrongKnowledgePoints),
                clock.instant(), true));
    }

    /**
     * Decides the course once a course test is consumed. The course test works as a topic test does: at 70% or more the
     * course is passed; otherwise the learner gets remediation, and may retest when its reviews are done. The weighted
     * total is stored with the outcome as its component scores.
     */
    public void afterCourseTest(UUID userId, UUID courseId, UUID attemptId, Set<UUID> wrongKnowledgePoints) {
        if (data.awaitingExaminer(userId, courseId)
                || outcomes.find(userId, courseId).filter(value -> value.status() == CourseOutcome.Status.PASSED).isPresent()) return;
        CourseScoreConfig config = configs.effective(courseId);
        var evaluation = scores.evaluate(userId, courseId, config, milestones.countForEvent(courseId));
        double total = evaluation.score().total();
        var components = CourseScoreService.asMap(evaluation);
        if (scores.passes(evaluation)) {
            outcomes.save(new CourseOutcome(userId, courseId, CourseOutcome.Status.PASSED, total, components,
                    attemptId, List.of(), List.of(), clock.instant(), false));
            CourseProgress progress = courseProgress.findAll(userId).get(courseId);
            if (progress == null) progress = CourseProgress.restore(userId, courseId, null);
            if (progress.pass(clock.instant())) courseProgress.save(progress);
            badges.onCoursePassed(userId);
            return;
        }
        List<UUID> reviewIds = blockingReviewsOf(userId, wrongKnowledgePoints);
        List<String> errors = data.topErrors(userId, attemptId, TOP_ERRORS).stream()
                .map(CourseScoreData.ErrorCount::code).toList();
        outcomes.save(new CourseOutcome(userId, courseId, CourseOutcome.Status.REMEDIATION, total, components,
                attemptId, errors, reviewIds, clock.instant(), !reviewIds.isEmpty()));
        flags.insert(new RemediationFlag(UUID.randomUUID(), userId, courseId, null, RemediationFlag.Kind.POST_COURSE,
                attemptId, reviewIds, clock.instant(), true));
    }

    /** Finishes a deferred decision, or upgrades remediation, after the last missing score arrived in this transaction. */
    public void reconsider(UUID userId, UUID courseId) {
        if (data.awaitingExaminer(userId, courseId)) return;
        var existing = outcomes.find(userId, courseId);
        if (existing.filter(value -> value.status() == CourseOutcome.Status.PASSED).isPresent()) return;
        var latest = data.latestFinal(userId, courseId);
        if (latest.isEmpty()) return;
        if (existing.isPresent()) {
            CourseScoreConfig config = configs.effective(courseId);
            var evaluation = scores.evaluate(userId, courseId, config, milestones.countForEvent(courseId));
            if (!scores.passes(evaluation)) return;
        }
        UUID attemptId = latest.get().attemptId();
        afterCourseTest(userId, courseId, attemptId, data.wrongKnowledgePoints(userId, attemptId));
    }

    /** The learner's pending blocking reviews of the given knowledge points, oldest first. */
    private List<UUID> blockingReviewsOf(UUID userId, Set<UUID> knowledgePoints) {
        return reviews.findPending(userId).stream().filter(PendingReview::blocking)
                .filter(review -> knowledgePoints.contains(review.knowledgePointId()))
                .map(PendingReview::reviewId).toList();
    }
}
