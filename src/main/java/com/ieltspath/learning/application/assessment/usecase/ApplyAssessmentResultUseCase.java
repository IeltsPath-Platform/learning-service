package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.assessment.command.AssessmentResult.ItemResult;
import com.ieltspath.learning.application.assessment.command.AssessmentResult.KnowledgePointJudgment;
import com.ieltspath.learning.application.assessment.command.AssessmentResult;
import com.ieltspath.learning.application.mockexam.usecase.RefundMockExamFeeUseCase;
import com.ieltspath.learning.application.assessment.port.AssessmentResultLog;
import com.ieltspath.learning.application.assessment.service.CourseOutcomeService;
import com.ieltspath.learning.application.assessment.service.PlacementAssignmentCompleter;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.application.review.service.ReviewReevaluation;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.domain.assessment.aggregate.CourseTestAssignment;
import com.ieltspath.learning.domain.assessment.aggregate.LearnerPlacement;
import com.ieltspath.learning.domain.assessment.aggregate.PracticeTestAssignment;
import com.ieltspath.learning.domain.assessment.aggregate.TopicTestAssignment;
import com.ieltspath.learning.domain.assessment.repository.CourseTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.assessment.repository.TopicTestAssignmentRepository;
import com.ieltspath.learning.domain.curriculum.aggregate.LearnerCurriculum;
import com.ieltspath.learning.domain.curriculum.repository.CourseProgressRepository;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import com.ieltspath.learning.domain.shared.vo.BandLevel;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Applies one completed result version in a single transaction: mastery evidence, the topic and course test records,
 * review insertion and what a test means for the course. Versions are idempotent per attempt; a regrade replaces the attempt's earlier evidence.
 */
@Service
public class ApplyAssessmentResultUseCase {
    private static final Logger log = LoggerFactory.getLogger(ApplyAssessmentResultUseCase.class);
    private static final Set<String> REVIEWED_TYPES = Set.of("TOPIC_GATE", "COURSE_GATE", "MOCK");

    private final LearnerLock lock;
    private final KnowledgeEvidenceRepository evidence;
    private final LearnerCurriculumRepository curricula;
    private final AssessmentResultLog results;
    private final TopicTestAssignmentRepository assignments;
    private final ReviewReevaluation reviews;
    private final LearnerPlacementRepository placements;
    private final CourseProgressRepository courseProgress;
    private final CourseTestAssignmentRepository courseAssignments;
    private final com.ieltspath.learning.domain.assessment.repository.PracticeTestAssignmentRepository practiceAssignments;
    private final PlacementAssignmentCompleter assignmentCompleter;
    private final QuestionEvents questionEvents;
    private final MasteryProfileUpdater masteryProfiles;
    private final CourseOutcomeService outcomes;
    private final AssessmentEssayLookup essays;
    private final WritingMasteryCounting counting;
    private final WritingObjectiveFilter writingFilter;
    private final RefundMockExamFeeUseCase mockFeeRefund;
    private final Clock clock = Clock.systemUTC();
    private com.ieltspath.learning.domain.shared.repository.DeletedUserRepository deletedUsers;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDeletedUsers(com.ieltspath.learning.domain.shared.repository.DeletedUserRepository deletedUsers) {
        this.deletedUsers = deletedUsers;
    }

    public ApplyAssessmentResultUseCase(LearnerLock lock, KnowledgeEvidenceRepository evidence,
                                        LearnerCurriculumRepository curricula, AssessmentResultLog results,
                                        TopicTestAssignmentRepository assignments, ReviewReevaluation reviews,
                                        LearnerPlacementRepository placements, CourseProgressRepository courseProgress,
                                        CourseTestAssignmentRepository courseAssignments,
                                        com.ieltspath.learning.domain.assessment.repository.PracticeTestAssignmentRepository practiceAssignments,
                                        PlacementAssignmentCompleter assignmentCompleter,
                                        QuestionEvents questionEvents, MasteryProfileUpdater masteryProfiles,
                                        CourseOutcomeService outcomes, AssessmentEssayLookup essays,
                                        WritingMasteryCounting counting, WritingObjectiveFilter writingFilter,
                                        RefundMockExamFeeUseCase mockFeeRefund) {
        this.writingFilter = writingFilter;
        this.essays = essays;
        this.counting = counting;
        this.mockFeeRefund = mockFeeRefund;
        this.practiceAssignments = practiceAssignments;
        this.assignmentCompleter = assignmentCompleter;
        this.outcomes = outcomes;
        this.questionEvents = questionEvents;
        this.masteryProfiles = masteryProfiles;
        this.lock = lock;
        this.evidence = evidence;
        this.curricula = curricula;
        this.results = results;
        this.assignments = assignments;
        this.reviews = reviews;
        this.placements = placements;
        this.courseProgress = courseProgress;
        this.courseAssignments = courseAssignments;
    }

    @Transactional
    public void execute(AssessmentResult result) {
        UUID userId = result.userId();
        if (deletedUsers != null && deletedUsers.isDeleted(userId)) {
            log.info("Assessment result skipped for deleted user: eventId={}, userId={}", result.eventId(), userId);
            return;
        }
        lock.lock(userId);
        Optional<Integer> applied = results.appliedVersion(userId, result.attemptId());
        if (applied.isPresent() && applied.get() >= result.resultVersion()) {
            log.info("Assessment result already applied: eventId={}, attemptId={}, version={}",
                    result.eventId(), result.attemptId(), result.resultVersion());
            return;
        }
        Set<UUID> regradedKps = Set.of();
        var delayedTopic = applied.isPresent() && "TOPIC_GATE".equals(result.assessmentType())
                ? assignments.findConsumedBy(userId, result.attemptId()).filter(TopicTestAssignment::awaitingExaminer)
                : Optional.<TopicTestAssignment>empty();
        var delayedPractice = applied.isPresent() && "OFFICIAL_PRACTICE".equals(result.assessmentType())
                ? practiceAssignments.findConsumedBy(userId, result.attemptId()).filter(PracticeTestAssignment::awaitingExaminer)
                : Optional.<PracticeTestAssignment>empty();
        boolean completingPending = delayedTopic.isPresent() || delayedPractice.isPresent();
        Set<UUID> previousQuestions = completingPending
                ? questionEvents.assessmentQuestions(userId, result.attemptId()) : Set.of();
        if (applied.isPresent()) {
            regradedKps = evidence.removeAssessmentEvidence(userId, result.attemptId());
            questionEvents.removeAssessmentEvents(userId, result.attemptId());
        }
        results.recordVersion(userId, result.attemptId(), result.resultVersion(), result.resultId());
        // Every assessment type logs its items, placement included. An item the grader did not judge keeps a null correct.
        List<QuestionAttemptEvent> items = new ArrayList<>();
        for (ItemResult item : result.items()) {
            items.add(new QuestionAttemptEvent(userId, item.questionVersionId(),
                    item.knowledgePoints().stream().map(KnowledgePointJudgment::knowledgePointId).distinct().toList(),
                    item.isCorrect(), item.score(), item.maxScore(), item.durationMs(), item.errorCode(),
                    QuestionEventSource.ASSESSMENT, item.itemResultId(), result.attemptId(), true, null));
        }
        questionEvents.record(items);
        // A mock exam that could not be fully graded costs the learner nothing; what was graded still counts below.
        if ("MOCK".equals(result.assessmentType()) && result.partial()) mockFeeRefund.execute(result.attemptId());
        if ("PLACEMENT".equals(result.assessmentType())) {
            applyPlacement(result);
            return;
        }
        // A practice test is course work only when it counts for a course milestone. Otherwise it is free practice: its items
        // are logged above, but it moves no mastery and makes no review.
        boolean practiceTest = "OFFICIAL_PRACTICE".equals(result.assessmentType());
        var milestone = practiceTest && applied.isEmpty() ? openMilestone(result) : Optional.<PracticeTestAssignment>empty();
        boolean countsForCourse = !practiceTest
                || (applied.isEmpty() ? milestone.isPresent() : practiceAssignments.isConsumedBy(userId, result.attemptId()));
        if (!countsForCourse) {
            // Evidence kept from before this rule is taken out again if the attempt is regraded.
            if (!regradedKps.isEmpty()) masteryProfiles.rebuild(userId, regradedKps);
            return;
        }
        List<KnowledgeEvidence> judged = new ArrayList<>();
        Set<UUID> considered = new LinkedHashSet<>();
        Set<UUID> wrong = new HashSet<>();
        Set<UUID> newlyConsidered = new LinkedHashSet<>();
        Set<UUID> newlyWrong = new HashSet<>();
        // The result names its essays itself: Learning's own copy of them may arrive later than the result.
        Set<UUID> essayQuestions = new HashSet<>(essays.essayQuestionVersions(userId, result.attemptId()));
        result.items().stream().filter(ItemResult::essaySentToAi).map(ItemResult::questionVersionId)
                .forEach(essayQuestions::add);
        // Objective Writing answers contribute evidence but never raise ordinary reviews. Read the catalog once.
        var objectiveScope = writingFilter.scope(result.items().stream()
                .filter(item -> !essayQuestions.contains(item.questionVersionId()))
                .flatMap(item -> item.knowledgePoints().stream()).map(KnowledgePointJudgment::knowledgePointId).toList());
        for (ItemResult item : result.items()) {
            boolean essay = essayQuestions.contains(item.questionVersionId());
            List<KnowledgeEvidence> itemEvidence = new ArrayList<>();
            Set<UUID> itemWrong = new HashSet<>();
            for (KnowledgePointJudgment judgment : item.knowledgePoints()) {
                UUID kpId = judgment.knowledgePointId();
                // An untracked open Writing answer (examiner-only) keeps its existing no-evidence rule.
                if (!essay && item.isCorrect() == null && objectiveScope.excludesOrdinaryReview(kpId)) continue;
                Boolean correct = item.correctnessFor(judgment);
                if (correct == null) continue;
                if (!correct && (essay || !objectiveScope.excludesOrdinaryReview(kpId))) itemWrong.add(kpId);
                KnowledgeEvidence entry = KnowledgeEvidence.assessment(kpId, correct, LessonEvidenceReference.forAssessment(
                        result.resultId(), result.resultVersion(), item.itemResultId(), kpId),
                        result.attemptId(), result.resultVersion());
                itemEvidence.add(essay ? entry.forQuestion(item.questionVersionId()) : entry);
            }
            // An essay counts once per prompt: a retaken test, or a prompt another essay already counts for, is graded
            // but writes no evidence. An essay the grader could not judge claims nothing.
            if (essay && !itemEvidence.isEmpty() && !countsForPrompt(result, item)) continue;
            for (KnowledgePointJudgment judgment : item.knowledgePoints()) {
                if (essay || !objectiveScope.excludesOrdinaryReview(judgment.knowledgePointId())) {
                    considered.add(judgment.knowledgePointId());
                    if (!previousQuestions.contains(item.questionVersionId())) newlyConsidered.add(judgment.knowledgePointId());
                }
            }
            wrong.addAll(itemWrong);
            if (!previousQuestions.contains(item.questionVersionId())) newlyWrong.addAll(itemWrong);
            judged.addAll(itemEvidence);
        }
        evidence.append(userId, judged);
        if (applied.isPresent()) {
            // A regrade replaced earlier evidence, including points the new result no longer mentions.
            Set<UUID> affected = new HashSet<>(regradedKps);
            judged.forEach(item -> affected.add(item.knowledgePointId()));
            masteryProfiles.rebuild(userId, affected);
        } else {
            masteryProfiles.recordEvidence(userId, judged);
        }
        if (practiceTest) {
            // A milestone practice test counts for the course once; it never creates a blocking review.
            milestone.ifPresent(assignment -> consumeMilestone(result, assignment));
            delayedPractice.ifPresent(assignment -> {
                assignment.updatePendingResult(result.attemptId(), percentOf(result), result.partial());
                practiceAssignments.updateResult(assignment);
                if (!result.partial()) outcomes.reconsider(userId, assignment.courseId());
            });
            return;
        }
        // The gates record the test; what it means for the course needs the reviews of the wrong points, so it runs last.
        Runnable followUp = () -> { };
        if ("TOPIC_GATE".equals(result.assessmentType())) followUp = applyTopicGate(result, wrong, delayedTopic);
        if ("COURSE_GATE".equals(result.assessmentType())) followUp = applyCourseGate(result, wrong);
        if (REVIEWED_TYPES.contains(result.assessmentType())) reviews.execute(userId,
                completingPending ? newlyConsidered : considered, completingPending ? newlyWrong : wrong);
        followUp.run();
    }

    /**
     * True when the essay of this test item is the one that counts for its prompt. Content does not name the question of
     * a test essay to Learning, so the prompt is told by the question version the test served; the claim is held under a
     * reference of the attempt and the question, which stays the same when the result is regraded.
     */
    private boolean countsForPrompt(AssessmentResult result, ItemResult item) {
        return counting.claim(result.userId(), item.questionVersionId(), CountedPrompt.Source.ASSESSMENT,
                WritingMasteryCounting.assessmentRef(result.attemptId(), item.questionVersionId()));
    }

    /** The course milestone this result counts for; empty for a free practice test. */
    private Optional<PracticeTestAssignment> openMilestone(AssessmentResult result) {
        if (result.packageVersionId() == null) return Optional.empty();
        return practiceAssignments.findOpenForAttempt(result.userId(), result.packageVersionId(), result.completedAt());
    }

    private void consumeMilestone(AssessmentResult result, PracticeTestAssignment assignment) {
        if (assignment.consume(result.attemptId(), result.completedAt(), percentOf(result), result.partial())) {
            practiceAssignments.save(assignment);
        }
    }

    private static BigDecimal percentOf(AssessmentResult result) {
        BigDecimal score = result.items().stream().map(ItemResult::score).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal max = result.items().stream().map(ItemResult::maxScore).reduce(BigDecimal.ZERO, BigDecimal::add);
        return max.signum() == 0 ? BigDecimal.ZERO
                : score.multiply(BigDecimal.valueOf(100)).divide(max, 4, RoundingMode.HALF_UP);
    }

    private void applyPlacement(AssessmentResult result) {
        // A partial placement result still waits for an examiner: its band is not the learner's estimate yet, and the
        // complete version that follows writes it. The assignment below is finished either way.
        if (result.overallBand() != null && !result.partial()) {
            BandLevel band = new BandLevel(result.overallBand());
            var existing = placements.find(result.userId());
            if (existing.isEmpty()) {
                placements.save(LearnerPlacement.create(result.userId(), band, result.attemptId(),
                        result.submittedAt(), result.completedAt()));
            } else if (existing.get().record(band, result.attemptId(), result.submittedAt(), result.completedAt())) {
                placements.save(existing.get());
            }
        }
        // After the band is written, and in a transaction of its own: a failure of the match must not cost the band.
        if (result.packageVersionId() != null) {
            try {
                assignmentCompleter.complete(result.userId(), result.packageVersionId(), result.attemptId(),
                        result.submittedAt(), result.completedAt());
            } catch (RuntimeException exception) {
                log.warn("Could not match completed placement assignment: eventId={}, attemptId={}",
                        result.eventId(), result.attemptId(), exception);
            }
        }
    }

    /**
     * Only the first completed attempt after an assignment consumes it. The first topic test ever taken finishes the topic
     * and is its mid-course score, whatever the percent; 70% or more also passes the topic. Returns the follow-up that
     * needs the reviews of this result.
     */
    private Runnable applyTopicGate(AssessmentResult result, Set<UUID> wrong, Optional<TopicTestAssignment> delayed) {
        if (delayed.isPresent()) return applyDelayedTopic(result, wrong, delayed.get());
        if (result.packageVersionId() == null) {
            log.info("Topic gate result without package version: eventId={}", result.eventId());
            return () -> { };
        }
        var open = assignments.findOpenForAttempt(result.userId(), result.packageVersionId(), result.completedAt());
        if (open.isEmpty()) {
            log.info("Topic gate result without an open assignment: eventId={}", result.eventId());
            return () -> { };
        }
        BigDecimal percent = percentOf(result);
        TopicTestAssignment assignment = open.get();
        LearnerCurriculum curriculum = curricula.find(result.userId());
        boolean firstTest = curriculum.recordFirstTest(assignment.topicId(), clock.instant(), percent.doubleValue());
        boolean passed = assignment.consume(result.attemptId(), percent, result.partial(), firstTest);
        assignments.save(assignment);
        boolean newlyPassed = passed && curriculum.pass(assignment.topicId(), clock.instant());
        if (firstTest || newlyPassed) curricula.save(curriculum);
        return () -> outcomes.afterTopicTest(result.userId(), assignment.topicId(), result.attemptId(),
                percent.doubleValue(), firstTest && !result.partial(), wrong);
    }

    private Runnable applyDelayedTopic(AssessmentResult result, Set<UUID> wrong, TopicTestAssignment assignment) {
        BigDecimal percent = percentOf(result);
        boolean passed = assignment.updatePendingResult(result.attemptId(), percent, result.partial());
        assignments.updateResult(assignment);
        LearnerCurriculum curriculum = curricula.find(result.userId());
        if (assignment.countedFirstTest()) {
            curriculum.updateFirstTestPercent(assignment.topicId(), percent.doubleValue());
            curricula.updateFirstTestPercent(result.userId(), assignment.topicId(), percent.doubleValue());
        }
        if (passed && curriculum.pass(assignment.topicId(), clock.instant())) curricula.save(curriculum);
        UUID courseId = curriculum.topic(assignment.topicId()).map(topic -> topic.courseId()).orElse(null);
        return () -> {
            outcomes.afterTopicTest(result.userId(), assignment.topicId(), result.attemptId(), percent.doubleValue(),
                    assignment.countedFirstTest() && !result.partial(), wrong);
            if (!result.partial() && courseId != null) outcomes.reconsider(result.userId(), courseId);
        };
    }

    /**
     * The course test is consumed here; whether the learner passes the course is decided by the total score, not by this
     * test alone, once the reviews of its wrong points exist.
     */
    private Runnable applyCourseGate(AssessmentResult result, Set<UUID> wrong) {
        if (result.packageVersionId() == null) {
            log.info("Course gate result without package version: eventId={}", result.eventId());
            return () -> { };
        }
        var open = courseAssignments.findOpenForAttempt(result.userId(), result.packageVersionId(), result.completedAt());
        if (open.isEmpty()) {
            log.info("Course gate result without an open assignment: eventId={}", result.eventId());
            return () -> { };
        }
        BigDecimal score = result.items().stream().map(ItemResult::score).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal max = result.items().stream().map(ItemResult::maxScore).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal percent = max.signum() == 0 ? BigDecimal.ZERO
                : score.multiply(BigDecimal.valueOf(100)).divide(max, 4, RoundingMode.HALF_UP);
        CourseTestAssignment assignment = open.get();
        assignment.consume(result.attemptId(), percent);
        courseAssignments.save(assignment);
        return () -> outcomes.afterCourseTest(result.userId(), assignment.courseId(), result.attemptId(), wrong);
    }
}
