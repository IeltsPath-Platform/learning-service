package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.review.service.ErrorTrapReviews;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.TopicCatalog;
import com.ieltspath.learning.application.writing.command.HumanReviewResult;
import com.ieltspath.learning.application.writing.service.WritingCriterionReviews;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.service.HumanReviewEvidenceRule.ErrorMark;
import com.ieltspath.learning.domain.mastery.service.HumanReviewEvidenceRule.Mark;
import com.ieltspath.learning.domain.mastery.service.HumanReviewEvidenceRule.Outcome;
import com.ieltspath.learning.domain.mastery.service.HumanReviewEvidenceRule.TrapOutcome;
import com.ieltspath.learning.domain.mastery.service.HumanReviewEvidenceRule;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.service.ShortChecklistRule;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Applies an examiner's finished standalone Writing review the way the AI grade is applied: criterion bands become evidence for
 * their knowledge points, and each approved error code becomes a wrong answer on its trap point. The examiner's grade replaces
 * the AI's question and criterion evidence for the same essay, so the essay is not counted twice. Only the essay that counts for its prompt
 * is evidence (see {@link WritingMasteryCounting}): the examiner's result on any other essay of the same prompt is kept as
 * study points and the outcome only. Weak points get optional reviews; a repeated failure on another essay promotes an
 * existing review to blocking. Study points are kept for the learner to read. Applying is idempotent per essay.
 *
 * <p>A short writing answer has no rubric and no band: the examiner judged each item of the prompt's checklist. The review
 * must name exactly the items of the essay's stored prompt, otherwise it is refused and nothing is written. The items are
 * grouped by knowledge point as the AI's short grade is, each point becomes evidence on the same counting rule, and the
 * examiner's result replaces the AI's evidence for every point of the question. Rubric content is never read for it.
 *
 * <p>Two steps. First every read from Content and the catalog happens with no lock and no transaction, so a slow Content holds
 * nothing and a Content outage just makes the message retry. Then one short transaction under the learner's lock writes
 * everything from the data already read; it makes no Content call.
 *
 * <p>An essay of the practice library (free writing, no lesson) is outside the learner's path, as it is when the AI grades it:
 * the learner reads the study points, but nothing is recorded as evidence, no mastery profile changes and no review is made.
 */
@Service
public class ApplyHumanReviewResultUseCase {
    private static final String CRITERION_CODE_PREFIX = "DEMO_WRITING_CRITERION_";

    private final LearnerLock lock;
    private final WritingSubmissionRepository essays;
    private final HumanReviewRequestRepository requests;
    private final PracticeAttemptRepository attempts;
    private final GradingContent content;
    private final TopicCatalog topicCatalog;
    private final ErrorTrapCatalog traps;
    private final LessonAccess access;
    private final KnowledgeEvidenceRepository evidence;
    private final MasteryProfileUpdater profiles;
    private final ErrorTrapReviews errorTrapReviews;
    private final WritingCriterionReviews criterionReviews;
    private final ReviewItemRepository reviews;
    private final HumanReviewOutcomeRepository outcomes;
    private final WritingMasteryCounting counting;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final HumanReviewEvidenceRule rule = new HumanReviewEvidenceRule();
    private final ShortChecklistRule checklistRule = new ShortChecklistRule();
    private final int limit;
    private com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository fallbackSends;
    @org.springframework.beans.factory.annotation.Autowired
    void setFallbackSends(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository sends) {
        this.fallbackSends = sends;
    }
    private com.ieltspath.learning.domain.shared.repository.DeletedUserRepository deletedUsers;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDeletedUsers(com.ieltspath.learning.domain.shared.repository.DeletedUserRepository deletedUsers) {
        this.deletedUsers = deletedUsers;
    }

    public ApplyHumanReviewResultUseCase(LearnerLock lock, WritingSubmissionRepository essays,
                                         HumanReviewRequestRepository requests, PracticeAttemptRepository attempts,
                                         GradingContent content, TopicCatalog topicCatalog,
                                         ErrorTrapCatalog traps, LessonAccess access,
                                         KnowledgeEvidenceRepository evidence, MasteryProfileUpdater profiles,
                                         ErrorTrapReviews errorTrapReviews, WritingCriterionReviews criterionReviews,
                                         ReviewItemRepository reviews, HumanReviewOutcomeRepository outcomes,
                                         WritingMasteryCounting counting,
                                         ObjectMapper json, PlatformTransactionManager transactionManager,
                                         @Value("${learning.human-review.review-limit:2}") int limit) {
        if (limit < 0) throw new IllegalArgumentException("human-review.review-limit must not be negative");
        this.lock = lock;
        this.essays = essays;
        this.requests = requests;
        this.attempts = attempts;
        this.content = content;
        this.topicCatalog = topicCatalog;
        this.traps = traps;
        this.access = access;
        this.evidence = evidence;
        this.profiles = profiles;
        this.errorTrapReviews = errorTrapReviews;
        this.criterionReviews = criterionReviews;
        this.reviews = reviews;
        this.outcomes = outcomes;
        this.counting = counting;
        this.json = json;
        this.transaction = new TransactionTemplate(transactionManager);
        this.limit = limit;
    }

    /**
     * @throws IllegalArgumentException when the essay is not the learner's, or the review is not the one asked for it; the
     *                                  event is then refused rather than retried
     */
    public void execute(HumanReviewResult result) {
        if (deletedUsers != null && deletedUsers.isDeleted(result.learnerId())) {
            return;
        }
        // Applied before: nothing to read and nothing to write, so a redelivered event makes no Content call at all.
        if (outcomes.studyPointsOf(result.sourceSubmissionId()).isPresent()) return;
        Reads reads = readContent(result);
        transaction.executeWithoutResult(status -> apply(result, reads));
    }

    /** Everything the review needs from Content and the catalog, read before the lock and the transaction. */
    private record Reads(WritingSubmission essay, Outcome outcome, Set<UUID> known, List<FailedWritingCriterion> failed,
                         ErrorTraps trapCatalog, Map<UUID, LearningContentClient.KnowledgePoint> details,
                         BigDecimal overallBand, boolean passed, Map<UUID, Integer> availability,
                         List<ErrorTrapReviews.PlannedTrap> trapPlan) { }

    private Reads readContent(HumanReviewResult result) {
        UUID learnerId = result.learnerId();
        UUID essayId = result.sourceSubmissionId();
        WritingSubmission essay = essays.findOwned(essayId, learnerId)
                .orElseThrow(() -> new IllegalArgumentException("the source submission is not the learner's essay"));

        // A short answer is judged against a checklist and has no rubric, so it never asks Content for one. The review must
        // match the essay: a checklist for a short prompt only, and every short review carries one.
        boolean shortAnswer = essay.prompt().shortPrompt();
        if (shortAnswer != (result.checklist() != null)) {
            throw new IllegalArgumentException(shortAnswer
                    ? "a short writing review must carry its checklist" : "only a short writing review carries a checklist");
        }
        Map<String, UUID> pointByRubric = new LinkedHashMap<>();
        if (!shortAnswer) {
            LearningContentClient.Rubric rubric = content.getActiveRubric(essay.prompt().task());
            for (LearningContentClient.RubricCriterion criterion : rubric.criteria()) {
                if (criterion.knowledgePointId() != null) pointByRubric.putIfAbsent(criterion.code(), criterion.knowledgePointId());
            }
        }
        Set<String> approved = content.activeErrorTypes().stream().map(LearningContentClient.ErrorType::code)
                .collect(Collectors.toSet());
        ErrorTraps trapCatalog = traps.load();
        List<Mark> marks = result.criteria().stream().map(c -> new Mark(c.criterion(), c.band())).toList();
        List<ErrorMark> errors = result.errorCodes().stream().map(e -> new ErrorMark(e.code(), e.count())).toList();
        Outcome outcome = rule.derive(essay.prompt().task(), essay.prompt().passBand(), marks, pointByRubric, errors,
                trapCatalog.trapKpByCode(), approved);
        Map<UUID, Boolean> judgedByChecklist = shortAnswer ? checklistPoints(essay.prompt(), result.checklist()) : Map.of();
        BigDecimal overall = shortAnswer ? null : HumanReviewEvidenceRule.overallBand(marks);
        BigDecimal passBand = essay.prompt().passBand();
        boolean passed = shortAnswer ? requiredItemsPassed(essay.prompt(), result.checklist())
                : passBand != null && overall != null && overall.compareTo(passBand) >= 0;
        Map<UUID, Boolean> explicit = taskPoints(essay.prompt(), result.taskPoints());
        if (shortAnswer) {
            // No criterion bands: the points the checklist judged are the evidence, and the marked errors keep their traps.
            outcome = new Outcome(judgedByChecklist, Set.of(), List.of(), outcome.traps());
        } else {
            Map<UUID, Boolean> judged = new LinkedHashMap<>();
            if (passBand != null && overall != null && essay.prompt().knowledgePointIds() != null) {
                essay.prompt().knowledgePointIds().stream().filter(java.util.Objects::nonNull)
                        .forEach(point -> judged.put(point, passed));
            }
            judged.putAll(explicit);
            // A rubric criterion always wins if the question also names the same knowledge point.
            judged.putAll(outcome.correctByKnowledgePoint());
            outcome = new Outcome(judged, outcome.criterionKnowledgePoints(), outcome.failedCriteria(), outcome.traps());
        }

        // Criterion points must be in the learner's catalog. Trap points come from the local error-trap catalog, which is the
        // authority for them (as for the AI's error evidence), and they are left out of the catalog check.
        Set<UUID> criterionPoints = new LinkedHashSet<>(outcome.correctByKnowledgePoint().keySet());
        Set<UUID> known = criterionPoints.isEmpty() ? Set.of() : access.knownKnowledgePoints(learnerId, criterionPoints);
        List<FailedWritingCriterion> failed = new ArrayList<>(outcome.failedCriteria().stream()
                .filter(f -> known.contains(f.knowledgePointId())).map(f -> f.fromSubmission(essayId)).toList());
        Map<UUID, LearningContentClient.KnowledgePoint> details = knowledgePointDetails();
        Set<UUID> criterionKeys = outcome.criterionKnowledgePoints();
        (shortAnswer ? judgedByChecklist : explicit).forEach((point, correct) -> {
            if (!correct && known.contains(point) && !criterionKeys.contains(point)) {
                var detail = details.get(point);
                String code = detail == null || detail.code() == null ? point.toString() : detail.code();
                failed.add(FailedWritingCriterion.judgedFail(point, code).fromSubmission(essayId));
            }
        });

        Map<UUID, Integer> availability = Map.of();
        List<ErrorTrapReviews.PlannedTrap> trapPlan = List.of();
        if (!essay.isFree()) {
            availability = criterionReviews.writingAvailabilityOf(learnerId, failed);
            trapPlan = errorTrapReviews.plan(learnerId, essay.lessonId(), outcome.traps().stream()
                    .map(t -> new ErrorTrapReviews.MarkedErrorTrap(t.code(), t.trapKnowledgePointId(), t.count())).toList());
        }
        return new Reads(essay, outcome, known, failed, trapCatalog, details, overall, passed, availability, trapPlan);
    }

    /** An event may judge only points of the prompt frozen with this essay, regardless of later Content changes. */
    private static Map<UUID, Boolean> taskPoints(EssayPrompt prompt, List<HumanReviewResult.ChecklistMark> marks) {
        if (marks == null) return Map.of();
        if (prompt.shortPrompt() || marks.isEmpty() || marks.size() > 4) {
            throw new IllegalArgumentException("task points require a long essay and one to four judgments");
        }
        Set<UUID> expected = prompt.knowledgePointIds() == null ? Set.of() : new LinkedHashSet<>(prompt.knowledgePointIds());
        Map<UUID, Boolean> judged = new LinkedHashMap<>();
        for (var mark : marks) {
            UUID point = UUID.fromString(mark.code());
            if (!expected.contains(point) || judged.containsKey(point)
                    || !("PASS".equals(mark.judgment()) || "FAIL".equals(mark.judgment()))) {
                throw new IllegalArgumentException("task point judgments do not match the essay's prompt");
            }
            judged.put(point, mark.passed());
        }
        return judged;
    }

    /**
     * What the examiner's checklist says about each knowledge point of the prompt, by the same rule as the AI's short grade:
     * every required item of the point PASS is correct, any required FAIL is wrong. An item without a point is judged but
     * moves no mastery.
     *
     * @throws IllegalArgumentException when the reported codes are not exactly the items of the essay's stored prompt, so a
     *                                  review of another prompt version can never write evidence
     */
    private Map<UUID, Boolean> checklistPoints(EssayPrompt prompt, List<HumanReviewResult.ChecklistMark> marks) {
        Map<String, HumanReviewResult.ChecklistMark> byCode = new HashMap<>();
        marks.forEach(mark -> byCode.put(mark.code(), mark));
        Set<String> expected = prompt.checklist().stream().map(EssayPrompt.ChecklistItem::code).collect(Collectors.toSet());
        if (expected.isEmpty() || marks.size() != expected.size() || !byCode.keySet().equals(expected)) {
            throw new IllegalArgumentException("the checklist does not match the items of the essay's prompt");
        }
        List<WritingGrade.ChecklistJudgment> items = prompt.checklist().stream()
                .map(item -> new WritingGrade.ChecklistJudgment(item.code(), item.knowledgePointId(),
                        byCode.get(item.code()).passed() ? WritingGrade.Judgment.PASS : WritingGrade.Judgment.FAIL,
                        null, null, null, item.required()))
                .toList();
        Map<UUID, Boolean> points = new LinkedHashMap<>();
        for (WritingGrade.KnowledgeJudgment judgment : checklistRule.byKnowledgePoint(items, Map.of())) {
            if (judgment.judgment() != WritingGrade.Judgment.NOT_ASSESSED) {
                points.put(judgment.knowledgePointId(), judgment.judgment() == WritingGrade.Judgment.PASS);
            }
        }
        return points;
    }

    /** An examiner's FAIL on an optional item does not fail the answer. */
    private static boolean requiredItemsPassed(EssayPrompt prompt, List<HumanReviewResult.ChecklistMark> marks) {
        Set<String> optional = prompt.checklist().stream().filter(item -> !item.required())
                .map(EssayPrompt.ChecklistItem::code).collect(Collectors.toSet());
        return marks.stream().filter(mark -> !optional.contains(mark.code()))
                .allMatch(HumanReviewResult.ChecklistMark::passed);
    }

    /** The writes, under the learner's lock. Makes no Content call: everything it needs was read in {@link #readContent}. */
    private void apply(HumanReviewResult result, Reads reads) {
        UUID learnerId = result.learnerId();
        UUID essayId = result.sourceSubmissionId();
        UUID reviewSubmissionId = result.reviewSubmissionId();
        lock.lock(learnerId);
        if (outcomes.studyPointsOf(essayId).isPresent()) return;
        var fallback = fallbackSends == null ? java.util.Optional.<com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.Send>empty()
                : fallbackSends.find(essayId).filter(send -> send.userId().equals(learnerId) && "WRITING".equals(send.skill()));
        if (fallback.isPresent()) {
            var send = fallback.get();
            if (send.open()) {
                if (!com.ieltspath.learning.application.shared.service.ExaminerFallbackIdentity.matches(send, reviewSubmissionId, fallbackSends)) return;
                fallbackSends.recordReview(essayId, send.generation(), reviewSubmissionId);
                fallbackSends.complete(essayId, send.generation(), java.time.Instant.now());
            } else {
                if (fallbackSends.findByReview(learnerId, reviewSubmissionId).isPresent()) return;
                // A chosen review can finish before its create response is saved; retry until its mapping is present.
                if (requests.findReviewId(essayId).filter(reviewSubmissionId::equals).isEmpty()) {
                    throw new IllegalStateException("the chosen review mapping is not saved yet");
                }
            }
        }
        if (requests.findReviewId(essayId).isEmpty() && fallbackSends != null
                && fallbackSends.find(essayId).filter(send -> send.userId().equals(learnerId) && "WRITING".equals(send.skill())).isPresent()) {
            requests.insert(essayId, learnerId, reviewSubmissionId);
        }
        if (requests.findReviewId(essayId).filter(reviewSubmissionId::equals).isEmpty()) {
            throw new IllegalArgumentException("the review was not asked for this essay");
        }

        WritingSubmission essay = reads.essay();
        Outcome outcome = reads.outcome();
        Set<UUID> known = reads.known();
        List<FailedWritingCriterion> failed = reads.failed();
        List<TrapOutcome> marked = outcome.traps();

        if (essay.isFree()) {
            // Practice outside the course moves no mastery: the learner only reads what to study.
            recordOutcome(reviewSubmissionId, learnerId, essayId,
                    studyPoints(learnerId, marked, reads, failed).toString(), reads.overallBand(), reads.passed());
            return;
        }

        // A prompt counts toward mastery once. The examiner's result counts when it grades the essay that already holds the
        // prompt (it then replaces that essay's AI evidence) or when nothing holds the prompt yet (this essay takes it);
        // when another essay holds it, the result is feedback only.
        UUID questionId = essay.prompt().questionId();
        Optional<CountedPrompt> holder = counting.countedOf(learnerId, questionId);
        boolean replacesAi = holder.filter(held -> held.submissionRef().equals(essayId)).isPresent();
        CountedPrompt.Source source = essay.practiceAttemptId() == null
                ? CountedPrompt.Source.LESSON : CountedPrompt.Source.PRACTICE;
        if (!replacesAi && (holder.isPresent() || !counting.claim(learnerId, questionId, source, essayId))) {
            recordOutcome(reviewSubmissionId, learnerId, essayId,
                    studyPoints(learnerId, marked, reads, failed).toString(), reads.overallBand(), reads.passed());
            return;
        }

        Map<UUID, Boolean> judged = new LinkedHashMap<>();
        outcome.correctByKnowledgePoint().forEach((kp, correct) -> {
            if (known.contains(kp)) judged.put(kp, correct);
        });

        // Replace the question and criterion evidence of this essay. A short answer has no criterion bands;
        // its checklist replaces the evidence for every point of the question.
        Set<UUID> lost = Set.of();
        if (replacesAi) {
            Set<UUID> replaced = new LinkedHashSet<>(judged.keySet());
            replaced.addAll(outcome.correctByKnowledgePoint().keySet());
            if (essay.prompt().knowledgePointIds() != null) replaced.addAll(essay.prompt().knowledgePointIds());
            replaced.remove(null);
            List<UUID> aiReferences = aiReferences(essay, learnerId, replaced);
            lost = aiReferences.isEmpty() ? Set.of() : evidence.removeWritingEvidence(learnerId, aiReferences);
        }

        UUID questionVersionId = essay.prompt().questionVersionId();
        List<KnowledgeEvidence> appended = new ArrayList<>();
        judged.forEach((kp, correct) -> appended.add(KnowledgeEvidence.of(kp, correct, EvidenceSource.HUMAN_REVIEW,
                LessonEvidenceReference.forHumanReview(reviewSubmissionId, kp)).forQuestion(questionVersionId)));
        for (TrapOutcome trap : marked) {
            appended.add(KnowledgeEvidence.of(trap.trapKnowledgePointId(), false, EvidenceSource.ERROR_TRAP,
                    LessonEvidenceReference.forHumanReview(reviewSubmissionId, trap.trapKnowledgePointId()))
                    .forQuestion(questionVersionId));
        }
        // A short answer that wrote no evidence must not keep the prompt, or a later essay on it would never count.
        if (essay.prompt().shortPrompt() && !replacesAi && appended.isEmpty()) counting.release(learnerId, essayId);
        evidence.append(learnerId, appended);
        Set<UUID> affected = new LinkedHashSet<>(lost);
        appended.forEach(item -> affected.add(item.knowledgePointId()));
        if (!affected.isEmpty()) profiles.rebuild(learnerId, affected);

        // A criterion the examiner finds weak again while an optional review from ANOTHER essay still waits is no longer a
        // suggestion: that review blocks the lessons of its skill until it is done. A review this same essay raised is not
        // a second grade, so it stays optional.
        reviews.promoteCriterionReviewsToBlocking(learnerId,
                failed.stream().map(FailedWritingCriterion::knowledgePointId).collect(Collectors.toSet()), essayId);

        // A criterion the examiner grades at or above the pass band is no longer weak: its waiting optional Writing review is
        // closed as done. A blocking review is not closed, because the learner still has to do it.
        reviews.closeOptionalCriterionReviews(learnerId, judged.entrySet().stream()
                .filter(Map.Entry::getValue).map(Map.Entry::getKey).toList());

        // Optional reviews: the marked errors first (the examiner has seen them), then the weakest criteria.
        int trapReviews = errorTrapReviews.createPlanned(learnerId, reads.trapPlan(), limit);
        criterionReviews.createWithAvailability(learnerId, essay.lessonId(), failed, Math.max(0, limit - trapReviews),
                reads.availability());

        ArrayNode studyPoints = studyPoints(learnerId, marked, reads, failed);
        recordOutcome(reviewSubmissionId, learnerId, essayId, studyPoints.toString(), reads.overallBand(),
                reads.passed());
    }

    private void recordOutcome(UUID reviewId, UUID learnerId, UUID essayId, String studyPoints,
                               BigDecimal band, boolean passed) {
        if (outcomes.insertIfAbsent(reviewId, learnerId, essayId, studyPoints, band, passed)) {
            outcomes.markQuestionPointsApplied(essayId);
        }
    }

    /** AI evidence for this essay: lesson essays by their own id, practice essays by the attempt's request. */
    private List<UUID> aiReferences(WritingSubmission essay, UUID learnerId, Set<UUID> points) {
        List<UUID> references = new ArrayList<>();
        UUID attemptRequest = essay.practiceAttemptId() == null ? null
                : attempts.findOwned(learnerId, essay.practiceAttemptId()).map(PracticeAttempt::requestId).orElse(null);
        for (UUID point : points) {
            references.add(LessonEvidenceReference.forWriting(essay.id(), point));
            if (attemptRequest != null) {
                references.add(LessonEvidenceReference.forPracticeSet(attemptRequest, essay.prompt().questionVersionId(), point));
            }
        }
        return references;
    }

    /**
     * What the learner reads on the review: each marked error (its grammar point) and each weak criterion, with the review id
     * when the point now has an optional review. Names come from Content read beforehand; if Content could not answer, the names
     * are left out.
     */
    private ArrayNode studyPoints(UUID learnerId, List<TrapOutcome> marked, Reads reads, List<FailedWritingCriterion> failed) {
        Map<UUID, UUID> reviewByPoint = new HashMap<>();
        for (PendingReview pending : reviews.findPending(learnerId)) {
            reviewByPoint.putIfAbsent(pending.knowledgePointId(), pending.reviewId());
        }
        Map<UUID, LearningContentClient.KnowledgePoint> details = reads.details();

        ArrayNode points = json.createArrayNode();
        Set<UUID> described = new LinkedHashSet<>();
        for (TrapOutcome trap : marked) {
            UUID parent = reads.trapCatalog().parentByTrapKp().get(trap.trapKnowledgePointId());
            if (parent == null || !described.add(parent)) continue;
            ObjectNode point = json.createObjectNode().put("kind", "ERROR_CODE").put("errorCode", trap.code())
                    .put("count", trap.count());
            describe(point, parent, details, reviewByPoint);
            points.add(point);
        }
        for (FailedWritingCriterion criterion : failed) {
            if (!described.add(criterion.knowledgePointId())) continue;
            String code = criterion.code().startsWith(CRITERION_CODE_PREFIX)
                    ? criterion.code().substring(CRITERION_CODE_PREFIX.length()) : criterion.code();
            ObjectNode point = json.createObjectNode().put("kind", criterion.band() == null ? "KNOWLEDGE_POINT" : "CRITERION");
            if (criterion.band() != null) point.put("criterionCode", code).put("band", criterion.band());
            describe(point, criterion.knowledgePointId(), details, reviewByPoint);
            points.add(point);
        }
        return points;
    }

    private static void describe(ObjectNode point, UUID knowledgePointId,
                                 Map<UUID, LearningContentClient.KnowledgePoint> details, Map<UUID, UUID> reviewByPoint) {
        point.put("knowledgePointId", knowledgePointId.toString());
        LearningContentClient.KnowledgePoint detail = details.get(knowledgePointId);
        if (detail != null) {
            if (detail.code() != null) point.put("code", detail.code());
            if (detail.name() != null) point.put("name", detail.name());
            if (detail.hasPracticeSet()) point.put("practiceKnowledgePointId", knowledgePointId.toString());
        }
        UUID review = reviewByPoint.get(knowledgePointId);
        if (review != null) point.put("reviewItemId", review.toString());
    }

    private Map<UUID, LearningContentClient.KnowledgePoint> knowledgePointDetails() {
        try {
            Map<UUID, LearningContentClient.KnowledgePoint> found = new HashMap<>();
            for (LearningContentClient.Topic topic : topicCatalog.topics(false)) {
                if (topic.knowledgePoints() == null) continue;
                for (LearningContentClient.KnowledgePoint point : topic.knowledgePoints()) {
                    if (point != null && point.id() != null) found.putIfAbsent(point.id(), point);
                }
            }
            return found;
        } catch (RuntimeException unavailable) {
            return Map.of();
        }
    }
}
