package com.ieltspath.learning.application.usecase;

import com.ieltspath.learning.domain.vo.ErrorTraps;
import com.ieltspath.learning.application.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.exception.LearningRequestException;
import com.ieltspath.learning.application.port.LearnerLock;
import com.ieltspath.learning.application.service.QuestionEvents;
import com.ieltspath.learning.application.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.service.AnswerDurations;
import com.ieltspath.learning.domain.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.vo.QuestionEventSource;
import com.ieltspath.learning.application.port.LearningContentClient.Item;
import com.ieltspath.learning.application.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.port.LearningContentClient;
import com.ieltspath.learning.application.service.FirstAttemptMistakes;
import com.ieltspath.learning.application.service.FreePracticeSubmission;
import com.ieltspath.learning.application.service.GamificationRecorder;
import com.ieltspath.learning.application.service.HeartsService;
import com.ieltspath.learning.application.service.SpeakingPracticeBand;
import com.ieltspath.learning.application.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.service.SpeakingResultSignals;
import com.ieltspath.learning.application.service.SubmittedAnswers;
import com.ieltspath.learning.application.service.WritingCriterionReviews;
import com.ieltspath.learning.application.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.service.ErrorTrapReviews;
import com.ieltspath.learning.application.service.CriterionReviewCompletion;
import com.ieltspath.learning.application.service.TrapReviewCompletion;
import com.ieltspath.learning.application.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.domain.vo.FailedWritingCriterion;
import com.ieltspath.learning.domain.vo.GamificationSummary;
import com.ieltspath.learning.domain.vo.PracticeOrigin;
import com.ieltspath.learning.application.service.ItemGrading;
import com.ieltspath.learning.application.service.LessonEvidenceReference;
import com.ieltspath.learning.application.service.PracticeAccess;
import com.ieltspath.learning.application.service.PracticeProgress;
import com.ieltspath.learning.domain.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.service.LessonHintPolicy;
import com.ieltspath.learning.domain.service.PracticeReviewRule;
import com.ieltspath.learning.domain.service.SpeakingEvidenceRule;
import com.ieltspath.learning.domain.service.WritingEvidenceRule;
import com.ieltspath.learning.domain.service.ReviewRule;
import com.ieltspath.learning.domain.vo.EvidenceSource;
import com.ieltspath.learning.domain.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.vo.LearningSkill;
import com.ieltspath.learning.domain.vo.PracticeReviewCandidate;
import com.ieltspath.learning.domain.vo.PracticeSubmission;
import com.ieltspath.learning.domain.vo.PromotedReview;
import com.ieltspath.learning.domain.vo.PendingReview;
import com.ieltspath.learning.domain.vo.WritingSubmissionStatus;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.*;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
public class SubmitPracticeAttemptUseCase {
    private static final int MIN_SET_QUESTIONS = 3;
    private static final Set<String> SUGGESTION_TRIGGERS = Set.of("PRACTICE", "ERROR_PATTERN");
    private final LearnerLock lock;
    private final PracticeAccess access;
    private final LearningContentClient content;
    private final PracticeAttemptRepository attempts;
    private final ReviewItemRepository reviews;
    private final KnowledgeEvidenceRepository evidence;
    private final WritingSubmissionRepository essays;
    private final PracticeProgress progress;
    private final FirstAttemptMistakes mistakes;
    private final QuestionEvents questionEvents;
    private final MasteryProfileUpdater masteryProfiles;
    private final FreePracticeSubmission freePractice;
    private final GamificationRecorder gamificationRecorder;
    private final TransactionTemplate transaction;
    private final HeartsService hearts;
    private final WritingCriterionReviews criterionReviews;
    private final ErrorTrapEvidence errorTrapEvidence;
    private final SpeakingSubmissionRepository speaking;
    private final SpeakingPracticeSettings speakingSettings;
    private final HumanReviewOutcomeRepository outcomes;
    private final TrapReviewCompletion trapReviews;
    private final CriterionReviewCompletion criterionCompletion;
    private com.ieltspath.learning.domain.repository.AiResultReportRepository aiReports;
    private final ItemGrading grading = new ItemGrading();
    private final LessonHintPolicy hints = new LessonHintPolicy();
    private final PracticeReviewRule reviewRule = new PracticeReviewRule();
    private final WritingEvidenceRule writingEvidence = new WritingEvidenceRule();
    private final SpeakingEvidenceRule speakingEvidence = new SpeakingEvidenceRule();
    private final Clock clock = Clock.systemUTC();

    @Autowired
    public SubmitPracticeAttemptUseCase(LearnerLock lock, PracticeAccess access, LearningContentClient content,
                                        PracticeAttemptRepository attempts, ReviewItemRepository reviews,
                                        KnowledgeEvidenceRepository evidence, PracticeProgress progress,
                                        FirstAttemptMistakes mistakes, WritingSubmissionRepository essays,
                                        QuestionEvents questionEvents, MasteryProfileUpdater masteryProfiles,
                                        FreePracticeSubmission freePractice, GamificationRecorder gamificationRecorder,
                                        HeartsService hearts, WritingCriterionReviews criterionReviews,
                                        ErrorTrapEvidence errorTrapEvidence, SpeakingSubmissionRepository speaking,
                                        SpeakingPracticeSettings speakingSettings,
                                        HumanReviewOutcomeRepository outcomes,
            PlatformTransactionManager transactionManager, TrapReviewCompletion trapReviews,
            CriterionReviewCompletion criterionCompletion) {
        this.trapReviews = trapReviews;
        this.criterionCompletion = criterionCompletion;
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.access = access;
        this.content = content;
        this.attempts = attempts;
        this.reviews = reviews;
        this.evidence = evidence;
        this.progress = progress;
        this.mistakes = mistakes;
        this.essays = essays;
        this.questionEvents = questionEvents;
        this.masteryProfiles = masteryProfiles;
        this.freePractice = freePractice;
        this.gamificationRecorder = gamificationRecorder;
        this.hearts = hearts;
        this.criterionReviews = criterionReviews;
        this.errorTrapEvidence = errorTrapEvidence;
        this.speaking = speaking;
        this.speakingSettings = speakingSettings;
        this.outcomes = outcomes;
    }

    /** Wrong objective answers; essay and recorded items are graded by someone else and never cost a heart. */
    static int wrongObjectiveAnswers(ItemGrading.Graded graded) {
        int wrong = 0;
        for (int index = 0; index < graded.items().size(); index++) {
            if (!graded.grades().get(index).correct() && !ItemGrading.isOpenAnswer(graded.items().get(index))) wrong++;
        }
        return wrong;
    }

    /** How many times the transaction may stop to read from another service before it reads inline as a last resort. */
    private static final int MAX_REMOTE_READS = 3;

    /** What was read before the transaction opened, for a lesson attempt that still takes answers; all null otherwise. */
    private record Reads(LearningContentClient.Lesson lesson, PackageVersion version, List<LessonPracticeSet> sets) {
        static final Reads NONE = new Reads(null, null, null);
    }

    /** The practice-set availability read for exactly these points and excluded sets. */
    private record Availability(List<UUID> points, List<UUID> excluded, Map<UUID, Integer> counts) {
        boolean matches(List<UUID> wantedPoints, List<UUID> wantedExcluded) {
            return points.equals(wantedPoints) && excluded.equals(wantedExcluded);
        }
    }

    /** The question difficulties read for exactly these questions. */
    private record Difficulties(List<UUID> questions, Map<UUID, String> levels) { }

    private record Provided(Availability availability, Difficulties difficulties) {
        static final Provided NONE = new Provided(null, null);
    }

    /** Raised inside the transaction when it needs a read of another service; the use case reads it and runs again. */
    private abstract static class ReadNeeded extends RuntimeException {
        ReadNeeded() { super(null, null, false, false); }
    }

    private static final class AvailabilityNeeded extends ReadNeeded {
        final List<UUID> points;
        final List<UUID> excluded;
        AvailabilityNeeded(List<UUID> points, List<UUID> excluded) { this.points = points; this.excluded = excluded; }
    }

    private static final class DifficultiesNeeded extends ReadNeeded {
        final List<UUID> questions;
        DifficultiesNeeded(List<UUID> questions) { this.questions = questions; }
    }

    private record Outcome(PracticeSubmission response, List<ErrorTrapReviews.DueTrap> dueTraps,
                           List<FailedWritingCriterion> failedWriting, List<FailedWritingCriterion> failedSpeaking) {
        static Outcome of(PracticeSubmission response) { return new Outcome(response, List.of(), List.of(), List.of()); }
    }

    /**
     * The lesson, the package version, the lesson's practice sets and the error labels are read before the transaction opens.
     * The rest depends on how the set was graded, which depends on the learner's data: when the transaction reaches a read it
     * has not been given (the unseen sets of the weak points, the difficulty of the correct answers) it stops, the read is made
     * with nothing held, and it runs again. Nothing is written before those two points, so stopping costs only reads.
     */
    public PracticeSubmission execute(UUID userId, UUID attemptId, SubmitExerciseCommand command) {
        int heartsMax = hearts.planMax(userId); // Access answers before any transaction opens
        var found = attempts.findOwned(userId, attemptId);
        Reads reads = Reads.NONE;
        if (found.isPresent() && found.get().origin() != PracticeOrigin.FREE
                && found.get().acceptsAnswers(command.requestId())) {
            var lesson = access.load(found.get().lessonId());
            var version = content.getPackageVersion(found.get().packageVersionId());
            var sets = progress.lessonSets(found.get().lessonId());
            errorTrapEvidence.warmErrorTexts();
            reads = new Reads(lesson, version, sets);
        }
        Provided provided = Provided.NONE;
        for (int pass = 1; ; pass++) {
            Reads readsNow = reads;
            Provided providedNow = provided;
            boolean inline = pass > MAX_REMOTE_READS;
            try {
                Outcome outcome = transaction.execute(status -> executeLocked(userId, attemptId, command, heartsMax,
                        readsNow, providedNow, inline));
                trapReviews.run(userId, found.map(PracticeAttempt::lessonId).orElse(null), outcome.dueTraps(), attemptId);
                criterionCompletion.run(userId, found.map(PracticeAttempt::lessonId).orElse(null),
                        outcome.failedWriting(), outcome.failedSpeaking());
                return outcome.response();
            } catch (AvailabilityNeeded need) {
                var counts = content.practiceSetAvailability(need.points, need.excluded, MIN_SET_QUESTIONS);
                provided = new Provided(new Availability(need.points, need.excluded, counts == null ? Map.of() : counts),
                        provided.difficulties());
            } catch (DifficultiesNeeded need) {
                provided = new Provided(provided.availability(),
                        new Difficulties(need.questions, gamificationRecorder.difficultiesOf(need.questions)));
            }
        }
    }

    private Outcome executeLocked(UUID userId, UUID attemptId, SubmitExerciseCommand command, int heartsMax,
                                  Reads reads, Provided provided, boolean inline) {
        lock.lock(userId);
        PracticeAttempt attempt = attempts.findOwned(userId, attemptId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy lượt luyện tập."));
        if (!attempt.acceptsAnswers(command.requestId())) return Outcome.of(attempt.response());
        if (attempts.findByRequestId(command.requestId()).isPresent()) {
            throw new LearningRequestException(409, "REQUEST_CONFLICT", "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
        }
        // Free practice costs hearts too, so the gate sits before the branch that handles it.
        hearts.requireHearts(userId, heartsMax);
        if (attempt.origin() == PracticeOrigin.FREE) return Outcome.of(freePractice.submit(userId, attempt, command));
        // The attempt can only differ from the one read first if another request changed it; then read again here.
        boolean sameAttempt = reads.lesson() != null && reads.version() != null
                && reads.lesson().lessonId().equals(attempt.lessonId());
        var lesson = sameAttempt ? access.require(userId, reads.lesson()) : access.require(userId, attempt.lessonId());
        var version = sameAttempt ? reads.version() : content.getPackageVersion(attempt.packageVersionId());
        Map<UUID, GradedEssay> essaysByQuestion = gradedEssays(userId, attempt, version);
        Map<UUID, Boolean> essayPassed = new HashMap<>();
        essaysByQuestion.forEach((question, essay) -> essayPassed.put(question, essay.passed()));
        Map<UUID, SpeakingSubmission> recordedByQuestion = gradedRecordings(userId, attempt, version);
        Map<UUID, Item> itemsByQuestion = new HashMap<>();
        ItemGrading.orderedItems(version).forEach(item -> itemsByQuestion.put(item.questionVersionId(), item));
        recordedByQuestion.forEach((question, answer) ->
                essayPassed.put(question, recordedPassed(itemsByQuestion.get(question), answer)));
        var graded = grading.grade(version, command.answers(), "Bộ bài luyện tập", essayPassed);
        // A grading whose score an examiner found wrong (an accepted report) still decides the pass, but is no evidence
        // and raises no review: the learner may submit the set after the report was decided.
        Set<UUID> gradingIds = new HashSet<>();
        essaysByQuestion.values().forEach(essay -> {
            if (essay.submission() != null && essay.submission().id() != null) gradingIds.add(essay.submission().id());
        });
        recordedByQuestion.values().forEach(recording -> { if (recording.id() != null) gradingIds.add(recording.id()); });
        Set<UUID> discreditedGradings = aiReports == null || gradingIds.isEmpty()
                ? Set.of() : aiReports.acceptedForScore(userId, gradingIds);
        Set<UUID> revealed = attempts.revealedPackageIds(userId);
        boolean counted = !revealed.contains(attempt.packageId());
        List<KnowledgeEvidence> firstAnswers = new ArrayList<>();
        // Logged for every submission; a repeat of an already counted package is marked first_submission=false.
        Map<UUID, Long> durations = AnswerDurations.of(command.answers());
        Map<UUID, String> submittedAnswers = SubmittedAnswers.of(command.answers());
        List<QuestionAttemptEvent> events = new ArrayList<>();
        List<PracticeReviewRule.ItemOutcome> outcomes = new ArrayList<>();
        List<PracticeSubmission.Answer> results = new ArrayList<>();
        // Essay criterion points earn no milestone XP unless an item of this set also tests them.
        Set<UUID> itemKps = new HashSet<>();
        Set<UUID> criterionOnly = new HashSet<>();
        List<FailedWritingCriterion> failedCriteria = new ArrayList<>();
        List<FailedWritingCriterion> failedSpeaking = new ArrayList<>();
        ErrorTraps trapCatalog = errorTrapEvidence.loadIfNeeded(graded.items().stream().anyMatch(
                item -> item.answerSpec().get("distractors") instanceof Map<?, ?> || ItemGrading.isSpeaking(item)));
        List<String> feedbackCodes = graded.errorCodes().stream().filter(Objects::nonNull).toList();
        Map<String, com.ieltspath.learning.application.service.ErrorTypeTexts.Text> errorTexts =
                errorTrapEvidence.knownErrorTexts(feedbackCodes);
        Map<LearningSkill, List<PracticeReviewRule.ItemOutcome>> outcomesBySkill = new EnumMap<>(LearningSkill.class);
        for (int index = 0; index < graded.items().size(); index++) {
            var item = graded.items().get(index);
            var grade = graded.grades().get(index);
            Set<UUID> kps = new LinkedHashSet<>();
            for (var mapping : item.knowledgePointMappings()) kps.add(mapping.knowledgePointId());
            var outcome = new PracticeReviewRule.ItemOutcome(kps, grade.correct());
            SpeakingSubmission recorded = recordedByQuestion.get(item.questionVersionId());
            GradedEssay reportedEssay = essaysByQuestion.get(item.questionVersionId());
            boolean discredited = (reportedEssay != null && !reportedEssay.byExaminer() && reportedEssay.submission() != null
                    && reportedEssay.submission().id() != null
                    && discreditedGradings.contains(reportedEssay.submission().id()))
                    || (recorded != null && recorded.id() != null && discreditedGradings.contains(recorded.id()));
            // A recorded answer weighs on mastery only: its points are not sent to review when it falls short.
            if (recorded == null && !discredited) outcomes.add(outcome);
            LearningSkill itemSkill = graded.itemSkills().get(index);
            if (itemSkill != null && recorded == null && !discredited) {
                outcomesBySkill.computeIfAbsent(itemSkill, ignored -> new ArrayList<>()).add(outcome);
            }
            itemKps.addAll(kps);
            GradedEssay essayGrade = essaysByQuestion.get(item.questionVersionId());
            WritingSubmission essay = essayGrade == null ? null : essayGrade.submission();
            Map<UUID, Boolean> evidenceByKp = new LinkedHashMap<>();
            Set<UUID> spokenTraps = Set.of();
            String errorCode = graded.errorCodes().get(index);
            if (essayGrade != null && essayGrade.byExaminer()) {
                // The examiner's criterion evidence and reviews were written when the examiner graded the essay. Here only the
                // question's own points count, on the examiner's pass.
                for (UUID kp : kps) evidenceByKp.put(kp, grade.correct());
            } else if (discredited) {
                // The examiner found this AI score wrong: nothing from it reaches mastery or reviews.
            } else if (essay != null) {
                var essayOutcome = writingEvidence.derive(kps, essay.prompt().passBand(), grade.correct(), essay.grade());
                evidenceByKp.putAll(essayOutcome.correctByKnowledgePoint());
                criterionOnly.addAll(essayOutcome.criterionKnowledgePoints());
                if (counted) essayOutcome.failedCriteria().forEach(criterion ->
                        failedCriteria.add(criterion.fromSubmission(essay.id())));
                errorCode = essayOutcome.dominantErrorCode();
            } else if (recorded != null) {
                // Only a speech the grader could trust is evidence; otherwise the answer is shown but moves nothing.
                if (SpeakingResultSignals.usableAsEvidence(recorded)) {
                    var spoken = speakingEvidence.derive(kps, BigDecimal.valueOf(passBandOf(item)), grade.correct(),
                            SpeakingResultSignals.criteria(recorded), SpeakingResultSignals.errorCodes(recorded),
                            trapCatalog == null ? Map.of() : trapCatalog.trapKpByCode());
                    evidenceByKp.putAll(spoken.correctByKnowledgePoint());
                    criterionOnly.addAll(spoken.criterionKnowledgePoints());
                    spokenTraps = spoken.trapKnowledgePoints();
                    // The review remembers the recording whose grade found the criterion weak, so a report of that
                    // grading can find it again.
                    if (counted) spoken.failedCriteria().forEach(criterion ->
                            failedSpeaking.add(criterion.fromSubmission(recorded.id())));
                }
            } else {
                for (UUID kp : kps) evidenceByKp.put(kp, grade.correct());
            }
            EvidenceSource source = recorded != null ? EvidenceSource.LESSON_SPEAKING : EvidenceSource.PRACTICE_SET;
            if (counted) for (var entry : evidenceByKp.entrySet()) firstAnswers.add(KnowledgeEvidence.of(entry.getKey(),
                    entry.getValue(), source,
                    LessonEvidenceReference.forPracticeSet(command.requestId(), item.questionVersionId(), entry.getKey()))
                    .forQuestion(item.questionVersionId()));
            // An error the grader marked in the recording is evidence against its trap point, as a marked error is in an essay.
            if (counted) for (UUID trap : spokenTraps) {
                firstAnswers.add(KnowledgeEvidence.of(trap, false, EvidenceSource.ERROR_TRAP,
                        LessonEvidenceReference.forPracticeSet(command.requestId(), item.questionVersionId(), trap))
                        .forQuestion(item.questionVersionId()));
                criterionOnly.add(trap);
            }
            if (counted && recorded == null && !discredited) errorTrapEvidence.append(firstAnswers, criterionOnly,
                    item.answerSpec(), grade.correct(), errorCode, item.questionVersionId(),
                    kp -> LessonEvidenceReference.forPracticeSet(command.requestId(), item.questionVersionId(), kp),
                    trapCatalog);
            events.add(QuestionAttemptEvent.of(userId, item.questionVersionId(), List.copyOf(kps), grade.correct(),
                    durations.get(item.questionVersionId()), errorCode,
                    QuestionEventSource.PRACTICE_SET, command.requestId(), counted));
            results.add(new PracticeSubmission.Answer(item.questionVersionId(), grade.correct(),
                    grade.correctAnswer(), item.explanation(),
                    hints.afterAnswer(grade.correct(), item.answerSpec(), item.options(), item.hint()),
                    errorTrapEvidence.practiceFeedback(errorCode, errorTexts),
                    submittedAnswers.get(item.questionVersionId())));
        }
        criterionOnly.removeAll(itemKps);
        List<PracticeReviewCandidate> candidates = List.of();
        List<PromotedReview> promoted = List.of();
        if (counted && !graded.passed()) {
            Set<UUID> kps = new HashSet<>();
            for (var item : outcomes) kps.addAll(item.knowledgePointIds());
            Set<UUID> excluded = new HashSet<>(revealed);
            excluded.add(attempt.packageId());
            List<UUID> availabilityPoints = kps.stream().sorted(Comparator.comparing(UUID::toString)).toList();
            List<UUID> availabilityExcluded = excluded.stream().sorted(Comparator.comparing(UUID::toString)).toList();
            Map<UUID, Integer> availability = kps.isEmpty() ? Map.of()
                    : availabilityOf(provided, availabilityPoints, availabilityExcluded, inline);
            Set<UUID> blockingKps = new HashSet<>();
            Set<UUID> suggestionKps = new HashSet<>();
            Set<UUID> otherOptionalKps = new HashSet<>();
            for (PendingReview review : reviews.findPending(userId)) {
                if (review.blocking()) blockingKps.add(review.knowledgePointId());
                else if (SUGGESTION_TRIGGERS.contains(review.triggerKind())) suggestionKps.add(review.knowledgePointId());
                else otherOptionalKps.add(review.knowledgePointId());
            }
            var needs = reviewNeeds(graded, outcomes, outcomesBySkill, blockingKps, availability);
            // Weak again while the system's suggestion is still pending: that review now blocks.
            Set<UUID> repeatKps = needs.stream().map(PracticeReviewRule.Need::knowledgePointId)
                    .filter(suggestionKps::contains).collect(Collectors.toSet());
            promoted = reviews.promoteSuggestionsToBlocking(userId, repeatKps);
            // First weakness: a suggestion. A point holding a review the learner picked gets no second review.
            var fresh = needs.stream().filter(need -> !suggestionKps.contains(need.knowledgePointId())
                    && !otherOptionalKps.contains(need.knowledgePointId())).toList();
            Set<UUID> wrongInLesson = fresh.isEmpty() ? Set.of() : mistakes.of(userId, lesson);
            Map<UUID, LearningSkill> kpSkills = new HashMap<>();
            if (!fresh.isEmpty()) evidence.findMasteryHistories(userId).stream().filter(history -> history.skill() != null)
                    .forEach(history -> kpSkills.put(history.knowledgePointId(), history.skill()));
            candidates = fresh.stream().map(need -> {
                var start = ReviewRule.initialStage(need.kpPercent(), wrongInLesson.contains(need.knowledgePointId()));
                return new PracticeReviewCandidate(UUID.randomUUID(), attempt.lessonId(), need.knowledgePointId(),
                        kpSkills.getOrDefault(need.knowledgePointId(), attempt.skill()), attempt.id(), need.kpPercent(),
                        start.stage(), start.theoryReason(), false);
            }).toList();
        }
        String transcript = ItemGrading.orderedSections(version).stream().filter(section -> section.audio() != null)
                .map(section -> section.audio().transcript()).findFirst().orElse(null);
        List<PracticeSubmission.ReviewCreated> created = new ArrayList<>();
        candidates.forEach(candidate -> created.add(new PracticeSubmission.ReviewCreated(candidate.reviewId(),
                candidate.knowledgePointId(), candidate.stage().name(), false)));
        promoted.forEach(review -> created.add(new PracticeSubmission.ReviewCreated(review.reviewId(),
                review.knowledgePointId(), review.stage().name(), true)));
        // XP only for the first counted submission of a set, as evidence is.
        GamificationSummary xp = counted
                ? gamificationRecorder.recordCorrectAnswers(userId, command.requestId(), graded.correctQuestionIds(),
                        () -> difficultiesOf(provided, graded.correctQuestionIds(), inline))
                : gamificationRecorder.current(userId);
        int wrong = wrongObjectiveAnswers(graded);
        HeartsService.Snapshot heartState = hearts.lose(userId, wrong);
        GamificationSummary gamification = xp.withHearts(wrong, heartState.hearts(), heartState.nextHeartAt());
        PracticeSubmission response = new PracticeSubmission(attemptId, graded.correct(), graded.total(),
                graded.percent(), graded.passed(), counted, List.copyOf(results), transcript, created,
                graded.skillScores(), gamification);
        attempt.recordResult(command.requestId(), response, clock.instant());
        attempts.saveResult(attempt);
        questionEvents.record(events);
        evidence.append(userId, firstAnswers);
        masteryProfiles.recordEvidence(userId, firstAnswers, criterionOnly);
        List<ErrorTrapReviews.DueTrap> dueTraps = counted ? errorTrapEvidence.dueReviews(userId, firstAnswers) : List.of();
        reviews.insertPracticePending(userId, candidates);
        progress.refreshPassForLesson(userId, attempt.lessonId(),
                sameAttempt && reads.sets() != null ? reads.sets() : progress.lessonSets(attempt.lessonId()));
        return new Outcome(response, dueTraps, counted ? failedCriteria : List.of(), counted ? failedSpeaking : List.of());
    }

    private Map<UUID, Integer> availabilityOf(Provided provided, List<UUID> points, List<UUID> excluded, boolean inline) {
        if (provided.availability() != null && provided.availability().matches(points, excluded)) {
            return provided.availability().counts();
        }
        if (!inline) throw new AvailabilityNeeded(points, excluded);
        var counts = content.practiceSetAvailability(points, excluded, MIN_SET_QUESTIONS);
        return counts == null ? Map.of() : counts;
    }

    private Map<UUID, String> difficultiesOf(Provided provided, List<UUID> questions, boolean inline) {
        if (provided.difficulties() != null && provided.difficulties().questions().equals(questions)) {
            return provided.difficulties().levels();
        }
        if (!inline) throw new DifficultiesNeeded(questions);
        return gamificationRecorder.difficultiesOf(questions);
    }

    /** An essay the attempt counts: its submission, whether it passed, and whether an examiner (not the AI) graded it. */
    @Autowired(required = false)
    void setAiReports(com.ieltspath.learning.domain.repository.AiResultReportRepository aiReports) {
        this.aiReports = aiReports;
    }

    private record GradedEssay(WritingSubmission submission, boolean passed, boolean byExaminer) { }

    /**
     * The newest submission of each essay of the set, keyed by question. An essay is ready when the AI has graded it, or when an
     * examiner has graded it (its result is applied). Otherwise the learner is asked to wait.
     */
    private Map<UUID, GradedEssay> gradedEssays(UUID userId, PracticeAttempt attempt, PackageVersion version) {
        var essayItems = ItemGrading.orderedItems(version).stream().filter(ItemGrading::isEssay).toList();
        if (essayItems.isEmpty()) return Map.of();
        var latest = essays.latestForPractice(userId, attempt.id());
        Map<UUID, GradedEssay> graded = new HashMap<>();
        for (var item : essayItems) {
            var submission = latest.get(item.questionVersionId());
            if (submission != null && submission.status() == WritingSubmissionStatus.GRADED) {
                graded.put(item.questionVersionId(), new GradedEssay(submission, Boolean.TRUE.equals(submission.passed()), false));
                continue;
            }
            var examiner = submission == null || submission.status() != WritingSubmissionStatus.AWAITING_EXAMINER
                    ? Optional.<HumanReviewOutcomeRepository.ExaminerResult>empty()
                    : outcomes.resultOf(submission.id());
            if (examiner.isEmpty()) {
                throw new LearningRequestException(409, "ESSAY_NOT_GRADED",
                        "Vui lòng nộp tất cả bài viết trong bộ đề và chờ chấm xong trước.");
            }
            graded.put(item.questionVersionId(), new GradedEssay(submission, examiner.get().passed(), true));
        }
        return graded;
    }

    /**
     * The recorded answer of the attempt, which must be GRADED before the attempt can be submitted. One submission
     * answers every recorded item of the set, so each of them must be one of its questions.
     */
    private Map<UUID, SpeakingSubmission> gradedRecordings(UUID userId, PracticeAttempt attempt, PackageVersion version) {
        var recordedItems = ItemGrading.orderedItems(version).stream().filter(ItemGrading::isSpeaking).toList();
        if (recordedItems.isEmpty()) return Map.of();
        SpeakingSubmission answer = speaking.findLatestForAttempt(userId, attempt.id())
                .filter(found -> found.status() == SpeakingSubmissionStatus.GRADED)
                .orElseThrow(() -> new LearningRequestException(409, "SPEAKING_NOT_GRADED",
                        "Vui lòng ghi âm câu trả lời và chờ chấm xong trước."));
        Map<UUID, SpeakingSubmission> graded = new HashMap<>();
        for (var item : recordedItems) {
            if (answer.recordingFor(item.questionVersionId()).isEmpty()) {
                throw new LearningRequestException(409, "SPEAKING_NOT_GRADED",
                        "Vui lòng ghi âm câu trả lời và chờ chấm xong trước.");
            }
            graded.put(item.questionVersionId(), answer);
        }
        return graded;
    }

    /** Passes at the item's own band, or at the practice default when the item names none. */
    private boolean recordedPassed(Item item, SpeakingSubmission answer) {
        BigDecimal band = SpeakingPracticeBand.of(answer);
        return band != null && band.doubleValue() >= passBandOf(item);
    }

    /** The item's own pass band, or the practice default when the item names none. */
    private double passBandOf(Item item) {
        return item != null && item.answerSpec().get("passBand") instanceof Number band ? band.doubleValue()
                : speakingSettings.passBand();
    }

    /**
     * Each objective skill below the pass mark is judged on its own items, so a weak Listening part of a mixed set
     * does not send its Reading knowledge points to review. Writing criteria use optional reviews separately. A set whose sections name
     * no skill is judged as a whole.
     */
    private List<PracticeReviewRule.Need> reviewNeeds(ItemGrading.Graded graded,
                                                      List<PracticeReviewRule.ItemOutcome> outcomes,
                                                      Map<LearningSkill, List<PracticeReviewRule.ItemOutcome>> bySkill,
                                                      Set<UUID> pending, Map<UUID, Integer> availability) {
        if (graded.skillScores().isEmpty()) {
            return reviewRule.derive(graded.percent(), true, outcomes, pending, availability);
        }
        List<PracticeReviewRule.Need> needs = new ArrayList<>();
        Set<UUID> claimed = new HashSet<>(pending);
        for (var score : graded.skillScores()) {
            if (score.passed() || score.skill() == LearningSkill.WRITING) continue;
            // A skill whose only items were recorded answers has no objective item to review.
            if (!bySkill.containsKey(score.skill())) continue;
            var skillNeeds = reviewRule.derive(score.percent(), true, bySkill.get(score.skill()), claimed,
                    availability);
            skillNeeds.forEach(need -> claimed.add(need.knowledgePointId()));
            needs.addAll(skillNeeds);
        }
        return needs;
    }
}
