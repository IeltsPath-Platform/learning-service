package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.assessment.result.CourseScoreResult;
import com.ieltspath.learning.application.assessment.port.CourseScoreData;
import com.ieltspath.learning.application.assessment.service.CourseScoreService;
import com.ieltspath.learning.application.curriculum.service.CourseMilestones;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.domain.assessment.repository.CourseOutcomeRepository;
import com.ieltspath.learning.domain.assessment.repository.CourseScoreConfigRepository;
import com.ieltspath.learning.domain.assessment.vo.CourseOutcome;
import com.ieltspath.learning.domain.assessment.vo.CourseScoreConfig;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.staff.repository.RemediationFlagRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The learner's score in one course: components, weights, total, threshold, decision and remediation. */
@Service
public class GetCourseScoreUseCase {
    private final LearnerCurriculumRepository curricula;
    private final CourseScoreConfigRepository configs;
    private final CourseScoreService scores;
    private final CourseScoreData data;
    private final CourseMilestones milestones;
    private final CourseOutcomeRepository outcomes;
    private final RemediationFlagRepository flags;
    private final TransactionTemplate reading;

    public GetCourseScoreUseCase(LearnerCurriculumRepository curricula, CourseScoreConfigRepository configs,
                                 CourseScoreService scores, CourseScoreData data, CourseOutcomeRepository outcomes,
                                 RemediationFlagRepository flags, CourseMilestones milestones,
                                 PlatformTransactionManager transactionManager) {
        this.reading = new TransactionTemplate(transactionManager);
        this.reading.setReadOnly(true);
        this.milestones = milestones;
        this.curricula = curricula;
        this.configs = configs;
        this.scores = scores;
        this.data = data;
        this.outcomes = outcomes;
        this.flags = flags;
    }

    /**
     * The milestone count is Content's: it is read, and kept, before the read-only transaction that works out the score,
     * and only once the course is known to be the learner's.
     */
    public CourseScoreResult execute(UUID userId, UUID courseId) {
        boolean known = Boolean.TRUE.equals(reading.execute(status -> curricula.find(userId).topics().stream()
                .anyMatch(topic -> courseId.equals(topic.courseId()))));
        if (!known) throw new LearningRequestException(404, "COURSE_NOT_FOUND", "Không tìm thấy khóa học.");
        int milestoneCount = milestones.countForRequest(courseId);
        return reading.execute(status -> score(userId, courseId, milestoneCount));
    }

    public record FinalTestFeedback(UUID courseId, List<String> topErrorCodes, UUID reviewId) {}

    public FinalTestFeedback feedback(UUID userId, UUID attemptId) {
        return reading.execute(status -> {
            var review = data.finalTestReview(userId, attemptId).orElseThrow(() ->
                    new LearningRequestException(404, "COURSE_TEST_RESULT_NOT_FOUND",
                            "Chưa tìm thấy kết quả thi cuối khóa."));
            var errors = data.topErrors(userId, attemptId, 5).stream().map(CourseScoreData.ErrorCount::code).toList();
            return new FinalTestFeedback(review.courseId(), errors, review.reviewId());
        });
    }

    private CourseScoreResult score(UUID userId, UUID courseId, int milestoneCount) {
        CourseScoreConfig config = configs.effective(courseId);
        var evaluation = scores.evaluate(userId, courseId, config, milestoneCount);
        var score = evaluation.score();
        var outcome = outcomes.find(userId, courseId);

        // A passed course keeps the decision it was passed with; everything else follows the current configuration.
        boolean decided = outcome.filter(value -> value.status() == CourseOutcome.Status.PASSED).isPresent();
        Map<String, Double> stored = decided ? outcome.get().components() : null;
        var components = decided
                ? new CourseScoreResult.Components(stored.get("practice"), stored.get("practiceTest"),
                        stored.get("process"), stored.get("mid"), stored.get("final"))
                : new CourseScoreResult.Components(evaluation.components().practice(),
                        evaluation.components().practiceTest(), score.process(), score.mid(), score.finalTest());
        String status = outcome.map(value -> value.status() == CourseOutcome.Status.PASSED ? "PASSED"
                        : value.retestReady() ? "RETEST_READY" : "REMEDIATION")
                .orElse("IN_PROGRESS");
        List<CourseScoreResult.Flag> remediation = flags.findByCourse(userId, courseId).stream()
                .map(flag -> new CourseScoreResult.Flag(flag.kind().name(), flag.topicId(), flag.open(),
                        flag.createdAt())).toList();
        // A decided course shows the weights its decision used, so total, components and weights agree.
        var weights = decided && stored.containsKey(CourseScoreService.WEIGHT_PROCESS)
                ? new CourseScoreResult.Weights(stored.get(CourseScoreService.WEIGHT_PROCESS),
                        stored.get(CourseScoreService.WEIGHT_MID), stored.get(CourseScoreService.WEIGHT_FINAL),
                        stored.get(CourseScoreService.SHARE_PRACTICE), stored.get(CourseScoreService.SHARE_PRACTICE_TEST))
                : new CourseScoreResult.Weights(score.processWeight(), score.midWeight(), score.finalWeight(),
                        score.practiceShare(), score.practiceTestShare());
        return new CourseScoreResult(courseId, status, components, weights,
                decided ? outcome.get().total() : score.total(), config.passThreshold().doubleValue(),
                config.midRemediationBelow().doubleValue(),
                outcome.map(CourseOutcome::topErrorCodes).orElse(List.of()), remediation,
                outcome.map(CourseOutcome::decidedAt).orElse(null), scores.awaitingExaminer(userId, courseId));
    }
}
