package com.ieltspath.learning.application.practice.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.writing.command.HumanReviewResult;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.review.service.ErrorTrapReviews;
import com.ieltspath.learning.application.practice.service.ItemGrading;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.writing.service.WritingCriterionReviews;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingExaminerOutcomeRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.mastery.service.HumanReviewEvidenceRule;
import com.ieltspath.learning.domain.mastery.service.HumanReviewEvidenceRule.Mark;
import com.ieltspath.learning.domain.mastery.service.SpeakingEvidenceRule;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Applies an examiner's finished review of a Speaking answer, the way {@link ApplyHumanReviewResultUseCase} applies one of an
 * essay. The four criterion bands and the overall band (the mean of the four, to the nearest half band) are kept with the
 * knowledge point each criterion maps to, and the Speaking error codes the examiner chose are kept as the errors an AI grade
 * marks.
 *
 * <p>For the answer of a lesson's practice attempt the examiner's grade also moves mastery now, as Writing's does: each criterion
 * is evidence for its own knowledge point (correct when its band reaches the item's pass band), each marked error is one wrong
 * answer on its trap point, and the optional reviews are made (the marked errors first, then the weakest criteria). Only the
 * question's own knowledge points are left to the attempt, which counts them on the examiner's pass when the learner submits.
 * Only the first time a set is done counts: when the learner redoes a set they already handed in, the examiner's grade is kept
 * and shown but moves nothing. An answer of the free practice library (no attempt) records nothing, as an AI grade of it does
 * not either.
 *
 * <p>Two steps. Everything from Content and the catalog is read with no lock and no transaction, so a slow Content holds
 * nothing and an outage just makes the message retry. Then one short transaction under the learner's lock writes it all and
 * makes no Content call. Applying is idempotent per submission.
 */
@Service
public class ApplySpeakingExaminerResultUseCase {
    private static final String SPEAKING_ERROR_PREFIX = "SPK_";

    private final LearnerLock lock;
    private final SpeakingSubmissionRepository submissions;
    private final SpeakingHumanReviewRequestRepository requests;
    private final SpeakingExaminerOutcomeRepository outcomes;
    private final PracticeAttemptRepository attempts;
    private final LearningContentClient content;
    private final ErrorTrapCatalog traps;
    private final KnowledgeEvidenceRepository evidence;
    private final MasteryProfileUpdater profiles;
    private final ErrorTrapReviews errorTrapReviews;
    private final WritingCriterionReviews criterionReviews;
    private final SpeakingPracticeSettings settings;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final SpeakingEvidenceRule rule = new SpeakingEvidenceRule();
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

    public ApplySpeakingExaminerResultUseCase(LearnerLock lock, SpeakingSubmissionRepository submissions,
                                              SpeakingHumanReviewRequestRepository requests,
                                              SpeakingExaminerOutcomeRepository outcomes,
                                              PracticeAttemptRepository attempts, LearningContentClient content,
                                              ErrorTrapCatalog traps, KnowledgeEvidenceRepository evidence,
                                              MasteryProfileUpdater profiles, ErrorTrapReviews errorTrapReviews,
                                              WritingCriterionReviews criterionReviews,
                                              SpeakingPracticeSettings settings, ObjectMapper json,
                                              PlatformTransactionManager transactionManager,
                                              @Value("${learning.human-review.review-limit:2}") int limit) {
        if (limit < 0) throw new IllegalArgumentException("human-review.review-limit must not be negative");
        this.lock = lock;
        this.submissions = submissions;
        this.requests = requests;
        this.outcomes = outcomes;
        this.attempts = attempts;
        this.content = content;
        this.traps = traps;
        this.evidence = evidence;
        this.profiles = profiles;
        this.errorTrapReviews = errorTrapReviews;
        this.criterionReviews = criterionReviews;
        this.settings = settings;
        this.json = json;
        this.transaction = new TransactionTemplate(transactionManager);
        this.limit = limit;
    }

    /** What the grade moves, read ahead of the lock: the evidence, and the data the optional reviews need. */
    private record Reads(UUID lessonId, Map<UUID, Boolean> criterionPoints,
                         List<ErrorTrapReviews.MarkedErrorTrap> markedTraps, List<FailedWritingCriterion> failed,
                         Map<UUID, Integer> availability, List<ErrorTrapReviews.PlannedTrap> trapPlan) { }

    /**
     * @return false when the review is not one of a Speaking answer (the caller then treats it as a Writing review); true
     *         when it was handled, even if nothing needed recording
     * @throws IllegalArgumentException when the review is not the one asked for the submission it names; the event is then
     *                                  refused rather than retried
     */
    public boolean execute(HumanReviewResult result) {
        UUID learnerId = result.learnerId();
        if (deletedUsers != null && deletedUsers.isDeleted(learnerId)) return true;
        if (fallbackSends != null && fallbackSends.find(result.sourceSubmissionId())
                .filter(send -> send.userId().equals(learnerId) && "SPEAKING".equals(send.skill())).isPresent()) {
            boolean accepted = Boolean.TRUE.equals(transaction.execute(status -> {
                lock.lock(learnerId);
                var send = fallbackSends.find(result.sourceSubmissionId()).orElseThrow();
                if (!send.open() || !com.ieltspath.learning.application.shared.service.ExaminerFallbackIdentity.matches(send, result.reviewSubmissionId(), fallbackSends)) return false;
                fallbackSends.recordReview(result.sourceSubmissionId(), send.generation(), result.reviewSubmissionId());
                fallbackSends.complete(result.sourceSubmissionId(), send.generation(), java.time.Instant.now());
                if (requests.findReviewId(result.sourceSubmissionId()).isEmpty()
                        && fallbackSends.find(result.sourceSubmissionId()).isPresent()) {
                    requests.insert(result.sourceSubmissionId(), learnerId, result.reviewSubmissionId());
                }
                return true;
            }));
            if (!accepted) return true;
        }
        Optional<UUID> asked = requests.findSubmissionId(result.reviewSubmissionId(), learnerId);
        if (asked.isEmpty()) return false;
        if (!asked.get().equals(result.sourceSubmissionId())) {
            throw new IllegalArgumentException("the review was not asked for this Speaking answer");
        }
        if (deletedUsers != null && deletedUsers.isDeleted(learnerId)) return true;
        SpeakingSubmission answer = submissions.findOwned(result.sourceSubmissionId(), learnerId)
                .orElseThrow(() -> new IllegalArgumentException("the source submission is not the learner's Speaking answer"));
        // Outside a lesson's practice attempt nothing is recorded: the learner reads the review itself.
        if (answer.practiceAttemptId() == null) return true;
        if (outcomes.find(answer.id()).isPresent()) return true;

        List<Mark> marks = result.criteria().stream().map(c -> new Mark(c.criterion(), c.band())).toList();
        BigDecimal overall = HumanReviewEvidenceRule.overallBand(marks);
        if (overall == null) throw new IllegalArgumentException("the Speaking review has no criterion band");
        LearningContentClient.Rubric rubric = content.getActiveRubric("SPEAKING");
        String signals = signalsOf(result, rubric);
        Reads reads = readContent(result, answer, rubric);

        transaction.executeWithoutResult(status -> {
            lock.lock(learnerId);
            if (outcomes.find(answer.id()).isPresent()) return;
            outcomes.insertIfAbsent(answer.id(), learnerId, result.reviewSubmissionId(), overall, signals);
            if (reads != null) record(result, reads);
        });
        return true;
    }

    /**
     * Null when the attempt moves no mastery: a free-practice attempt, one that no longer exists, or a set the learner has already
     * handed in before. Only the first time a set is done counts, whoever grades it (as the attempt's own submit does for the
     * set's points): a redo sent to an examiner is graded and shown to the learner but writes no evidence and makes no review.
     * The attempt being graded cannot be handed in yet, so a handed-in attempt of the set is always an earlier one.
     */
    private Reads readContent(HumanReviewResult result, SpeakingSubmission answer, LearningContentClient.Rubric rubric) {
        UUID learnerId = result.learnerId();
        PracticeAttempt attempt = attempts.findOwned(learnerId, answer.practiceAttemptId()).orElse(null);
        if (attempt == null || attempt.origin() == PracticeOrigin.FREE || attempt.lessonId() == null) return null;
        if (!attempts.revealedPackageIds(learnerId, List.of(attempt.packageId())).isEmpty()) return null;

        Map<String, UUID> pointByCriterion = pointsByCriterion(rubric);
        List<SpeakingEvidenceRule.Criterion> criteria = new ArrayList<>();
        for (HumanReviewResult.Criterion criterion : result.criteria()) {
            criteria.add(new SpeakingEvidenceRule.Criterion(criterion.criterion(),
                    pointByCriterion.get(criterion.criterion()), criterion.band()));
        }
        BigDecimal passBand = BigDecimal.valueOf(passBandOf(content.getPackageVersion(attempt.packageVersionId())));
        // The question's own points are the attempt's: they take the examiner's pass when the learner submits it.
        SpeakingEvidenceRule.Outcome outcome = rule.derive(List.of(), passBand, false, criteria, List.of(), Map.of());

        ErrorTraps trapCatalog = traps.load();
        List<ErrorTrapReviews.MarkedErrorTrap> marked = markedTraps(result, trapCatalog);
        List<FailedWritingCriterion> failed = outcome.failedCriteria().stream()
                .map(criterion -> criterion.fromSubmission(answer.id())).toList();
        Map<UUID, Integer> availability = criterionReviews.availabilityOf(learnerId, failed);
        List<ErrorTrapReviews.PlannedTrap> plan = errorTrapReviews.plan(learnerId, attempt.lessonId(), marked);
        return new Reads(attempt.lessonId(), outcome.correctByKnowledgePoint(), marked, failed, availability, plan);
    }

    /** The writes, under the learner's lock. Makes no Content call: everything it needs was read in {@link #readContent}. */
    private void record(HumanReviewResult result, Reads reads) {
        UUID learnerId = result.learnerId();
        UUID reviewSubmissionId = result.reviewSubmissionId();
        List<KnowledgeEvidence> appended = new ArrayList<>();
        reads.criterionPoints().forEach((kp, correct) -> appended.add(KnowledgeEvidence.of(kp, correct,
                EvidenceSource.HUMAN_REVIEW, LessonEvidenceReference.forHumanReview(reviewSubmissionId, kp))));
        for (ErrorTrapReviews.MarkedErrorTrap trap : reads.markedTraps()) {
            appended.add(KnowledgeEvidence.of(trap.trapKnowledgePointId(), false, EvidenceSource.ERROR_TRAP,
                    LessonEvidenceReference.forHumanReview(reviewSubmissionId, trap.trapKnowledgePointId())));
        }
        if (!appended.isEmpty()) {
            evidence.append(learnerId, appended);
            Set<UUID> affected = new LinkedHashSet<>();
            appended.forEach(item -> affected.add(item.knowledgePointId()));
            profiles.rebuild(learnerId, affected);
        }
        // Optional reviews: the marked errors first (the examiner has heard them), then the weakest criteria.
        int trapReviews = errorTrapReviews.createPlanned(learnerId, reads.trapPlan(), limit);
        criterionReviews.createForSpeakingWithAvailability(learnerId, reads.lessonId(), reads.failed(),
                Math.max(0, limit - trapReviews), reads.availability());
    }

    /**
     * The Speaking errors the examiner chose that have a trap point, one per trap point, most marked first. Only Speaking
     * codes count: a code of another skill names a trap point of that skill, which a recording is no evidence for.
     */
    private static List<ErrorTrapReviews.MarkedErrorTrap> markedTraps(HumanReviewResult result, ErrorTraps catalog) {
        Map<UUID, ErrorTrapReviews.MarkedErrorTrap> byTrap = new LinkedHashMap<>();
        for (HumanReviewResult.ErrorCount error : result.errorCodes()) {
            if (error.code() == null || !error.code().startsWith(SPEAKING_ERROR_PREFIX)) continue;
            UUID trap = catalog == null ? null : catalog.trapKpByCode().get(error.code());
            if (trap != null) byTrap.putIfAbsent(trap, new ErrorTrapReviews.MarkedErrorTrap(error.code(), trap, error.count()));
        }
        return List.copyOf(byTrap.values());
    }

    /** The item's own pass band, or the practice default when no recorded item names one. */
    private double passBandOf(LearningContentClient.PackageVersion version) {
        return ItemGrading.orderedItems(version).stream().filter(ItemGrading::isSpeaking).findFirst()
                .map(item -> item.answerSpec().get("passBand") instanceof Number band ? band.doubleValue() : null)
                .orElse(settings.passBand());
    }

    private static Map<String, UUID> pointsByCriterion(LearningContentClient.Rubric rubric) {
        Map<String, UUID> pointByCriterion = new LinkedHashMap<>();
        for (LearningContentClient.RubricCriterion criterion : rubric.criteria()) {
            if (criterion.knowledgePointId() != null) pointByCriterion.putIfAbsent(criterion.code(), criterion.knowledgePointId());
        }
        return pointByCriterion;
    }

    /**
     * The error codes the examiner chose, one row each, in the shape an AI grade keeps its marked errors. Only Speaking codes
     * count.
     */
    private static List<Map<String, Object>> markedErrors(HumanReviewResult result) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (HumanReviewResult.ErrorCount error : result.errorCodes()) {
            if (error.code() == null || !error.code().startsWith(SPEAKING_ERROR_PREFIX)) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", error.code());
            row.put("count", error.count());
            rows.add(row);
        }
        return rows;
    }

    /** The same shape an AI grade keeps: usable, and one row per criterion with its band and knowledge point. */
    private String signalsOf(HumanReviewResult result, LearningContentClient.Rubric rubric) {
        Map<String, UUID> pointByCriterion = pointsByCriterion(rubric);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (HumanReviewResult.Criterion criterion : result.criteria()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", criterion.criterion());
            row.put("band", criterion.band());
            UUID point = pointByCriterion.get(criterion.criterion());
            if (point != null) row.put("kpId", point.toString());
            rows.add(row);
        }
        Map<String, Object> signals = new LinkedHashMap<>();
        // The examiner heard the recording, so the grade is trusted as evidence without the checks made on an AI transcript.
        signals.put("usableAsEvidence", true);
        signals.put("criteria", rows);
        signals.put("errors", markedErrors(result));
        try {
            return json.writeValueAsString(signals);
        } catch (JsonProcessingException unreadable) {
            throw new IllegalStateException("the Speaking grade cannot be written", unreadable);
        }
    }
}
