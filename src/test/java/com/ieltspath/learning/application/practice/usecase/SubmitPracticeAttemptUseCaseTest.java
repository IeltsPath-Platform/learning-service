package com.ieltspath.learning.application.practice.usecase;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.shared.port.LearningContentClient.*;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.review.service.ReviewRule.ReviewCandidate;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.ieltspath.learning.application.gamification.service.GamificationRecorder;
import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.mastery.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.mastery.service.FirstAttemptMistakes;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.application.practice.service.FreePracticeSubmission;
import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.service.CriterionReviewCompletion;
import com.ieltspath.learning.application.review.service.TrapReviewCompletion;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.writing.service.InMemoryCountedPrompts;
import com.ieltspath.learning.application.writing.service.WritingCriterionReviews;
import com.ieltspath.learning.domain.gamification.vo.GamificationSummary;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;

class SubmitPracticeAttemptUseCaseTest {
    private final LearnerLock lock = mock(LearnerLock.class);
    private final PracticeAccess access = mock(PracticeAccess.class);
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final PracticeProgress progress = mock(PracticeProgress.class);
    private final FirstAttemptMistakes mistakes = mock(FirstAttemptMistakes.class);
    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final QuestionEvents events = mock(QuestionEvents.class);
    private final MasteryProfileUpdater mastery = mock(MasteryProfileUpdater.class);
    private final FreePracticeSubmission freePractice = mock(FreePracticeSubmission.class);
    private final GamificationRecorder gamification = mock(GamificationRecorder.class);
    private final HeartsService hearts = mock(HeartsService.class);
    private final WritingCriterionReviews criterionReviews = spy(new WritingCriterionReviews(reviews, attempts, content, 2, 2));
    private final ErrorTrapEvidence errorTrapEvidence = mock(ErrorTrapEvidence.class);
    private final com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository speaking =
            mock(com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository.class);
    private final HumanReviewOutcomeRepository humanOutcomes = mock(HumanReviewOutcomeRepository.class);
    private final com.ieltspath.learning.application.practice.service.PracticeAnswerSources answerSources =
            new com.ieltspath.learning.application.practice.service.PracticeAnswerSources(essays, speaking,
                    humanOutcomes,
                    com.ieltspath.learning.application.speaking.service.SpeakingSettingsFixture.enabled());
    private final InMemoryCountedPrompts counted = new InMemoryCountedPrompts();
    private final KnowledgePointCatalogRepository catalog = mock(KnowledgePointCatalogRepository.class);
    private final SubmitPracticeAttemptUseCase useCase = new SubmitPracticeAttemptUseCase(lock, access, content,
            attempts, reviews, evidence, progress,
            new com.ieltspath.learning.application.practice.service.PracticeReviewPlanner(reviews, mistakes, evidence, content),
            answerSources, events, mastery, freePractice, gamification,
            hearts, criterionReviews, errorTrapEvidence,
            mock(org.springframework.transaction.PlatformTransactionManager.class),
            mock(TrapReviewCompletion.class),
            new CriterionReviewCompletion(criterionReviews, lock,
                    mock(org.springframework.transaction.PlatformTransactionManager.class)),
            InMemoryCountedPrompts.countingOver(counted), new WritingObjectiveFilter(catalog));
    private final UUID drilledKp = UUID.randomUUID(), readingKp = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID(), lessonId = UUID.randomUUID(), attemptId = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID(), versionId = UUID.randomUUID(), essayId = UUID.randomUUID();
    private final UUID ta = UUID.randomUUID(), cc = UUID.randomUUID(), lr = UUID.randomUUID(), gra = UUID.randomUUID();
    private final UUID question = UUID.randomUUID(), otherEssay = UUID.randomUUID(), questionPoint = UUID.randomUUID();
    private WritingSubmission essay;

    @BeforeEach void setup() {
        PracticeAttempt attempt = mock(PracticeAttempt.class);
        when(attempts.findOwned(userId, attemptId)).thenReturn(Optional.of(attempt));
        when(attempt.acceptsAnswers(any())).thenReturn(true);
        when(attempt.id()).thenReturn(attemptId);
        when(attempt.lessonId()).thenReturn(lessonId);
        when(attempt.packageId()).thenReturn(packageId);
        when(attempt.packageVersionId()).thenReturn(versionId);
        when(attempt.origin()).thenReturn(PracticeOrigin.LESSON);
        when(attempt.skill()).thenReturn(LearningSkill.WRITING);
        when(attempts.revealedPackageIds(userId)).thenReturn(Set.of());
        when(content.getPackageVersion(versionId)).thenReturn(new PackageVersion(versionId, packageId,
                "PRACTICE_SET", null, Map.of(), List.of(new Section(UUID.randomUUID(), "Essay", "WRITING", null,
                0, null, List.of(new Item(essayId, 0, "Prompt", null, Map.of("type", "ESSAY"), null,
                BigDecimal.ONE, List.of()))))));
        essay = mock(WritingSubmission.class);
        when(essay.id()).thenReturn(essayId);
        when(essay.status()).thenReturn(WritingSubmissionStatus.GRADED);
        when(essay.passed()).thenReturn(false);
        when(essay.prompt()).thenReturn(new EssayPrompt(essayId, "Prompt", "TASK_1", 150, new BigDecimal("5.5"),
                "Chart facts", null, List.of(), List.of(), question));
        when(essay.grade()).thenReturn(new WritingGrade(List.of(criterion("TA", ta, "5.5"),
                criterion("CC", cc, "5.5"), criterion("LR", lr, "5.0"), criterion("GRA", gra, "4.5")),
                List.of(), "Summary", new BigDecimal("5.0")));
        when(essays.latestForPractice(userId, attemptId)).thenReturn(Map.of(essayId, essay));
        when(content.shortWritingAvailability(anyList(), anyList())).thenReturn(Map.of(lr, 3, gra, 3));
        when(gamification.recordCorrectAnswers(any(), any(), anyList(), any())).thenReturn(new GamificationSummary(0, false, 0, 1, false));
        when(gamification.current(userId)).thenReturn(new GamificationSummary(0, false, 0, 1, false));
        when(hearts.lose(userId, 0)).thenReturn(new HeartsService.Snapshot(5, 5, null, 5));
    }

    @Test void anEssayWhoseScoreAnExaminerFoundWrongBeforeTheSetWasSubmittedIsNoEvidenceAndRaisesNoReview() {
        AiResultReportRepository aiReports = mock(AiResultReportRepository.class);
        when(aiReports.acceptedForScore(eq(userId), argThat(ids -> ids.contains(essayId)))).thenReturn(Set.of(essayId));
        answerSources.setAiReports(aiReports);

        var result = useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        // The set is still graded on the essay as it stands; only what the wrong score would teach is left out.
        assertTrue(result.countedAsEvidence());
        verify(mastery).recordEvidence(eq(userId), argThat(List::isEmpty), anySet());
        verify(reviews, never()).insertCriterionPending(any(), any(), any(), any(), argThat(criteria -> !criteria.isEmpty()));
        verify(reviews, never()).insertPracticePending(any(), argThat(candidates -> !candidates.isEmpty()));
    }

    @Test void countedEssayCreatesOnlyTheFailedCriteriaAsOptionalReviews() {
        var result = useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));
        assertTrue(result.countedAsEvidence());
        verify(reviews).insertCriterionPending(eq(userId), eq(lessonId), eq(LearningSkill.WRITING), eq("WRITING_CRITERION"),
                argThat(criteria -> criteria.stream().allMatch(criterion -> essayId.equals(criterion.sourceSubmissionId()))
                        && criteria.stream().map(FailedWritingCriterion::knowledgePointId)
                                .collect(java.util.stream.Collectors.toSet()).equals(Set.of(gra, lr))));
        verify(errorTrapEvidence, never()).errorTexts(anyCollection());
    }

    @Test void revealedPackageWritesNoNewCriterionReviews() {
        when(attempts.revealedPackageIds(userId)).thenReturn(Set.of(packageId));
        var result = useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));
        assertFalse(result.countedAsEvidence());
        verify(criterionReviews, never()).create(any(), any(), anyCollection());
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test void theFirstGradedEssayOnAPromptTakesItAndItsEvidenceNamesTheQuestionVersion() {
        var result = useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertTrue(result.countedAsEvidence());
        CountedPrompt held = counted.find(userId, question).orElseThrow();
        assertEquals(essayId, held.submissionRef());
        assertEquals(CountedPrompt.Source.PRACTICE, held.source());
        verify(evidence).append(eq(userId), argThat(rows -> !rows.isEmpty()
                && rows.stream().allMatch(row -> essayId.equals(row.questionVersionId()))));
    }

    @Test void anEssayOnAPromptThatAnotherEssayAlreadyCountsForWritesNoEvidenceAndRaisesNoReview() {
        counted.claim(userId, question, CountedPrompt.Source.LESSON, otherEssay, java.time.Instant.now());

        var result = useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertTrue(result.countedAsEvidence(), "the set still counts; only the essay's prompt was already taken");
        verify(mastery).recordEvidence(eq(userId), argThat(List::isEmpty), anySet());
        verify(reviews, never()).insertCriterionPending(any(), any(), any(), any(), argThat(criteria -> !criteria.isEmpty()));
        assertEquals(otherEssay, counted.find(userId, question).orElseThrow().submissionRef());
    }

    @Test void aRetakenSetWritesNoEvidenceAndLeavesThePromptFree() {
        when(attempts.revealedPackageIds(userId)).thenReturn(Set.of(packageId));

        useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertTrue(counted.find(userId, question).isEmpty(), "a set that does not count takes no prompt");
        verify(mastery).recordEvidence(eq(userId), argThat(List::isEmpty), anySet());
    }

    @Test void anExaminerGradedEssayWritesTheQuestionPointsOnlyWhileTheEssayCountsForItsPrompt() {
        examinerGradedEssayOnAQuestionWithPoint();

        useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.size() == 1
                && ta.equals(rows.getFirst().knowledgePointId()) && rows.getFirst().correct()), anySet());
        assertEquals(essayId, counted.find(userId, question).orElseThrow().submissionRef());
    }

    @Test void anExaminerGradedEssayOnAPromptAnotherEssayCountsForWritesNoEvidence() {
        examinerGradedEssayOnAQuestionWithPoint();
        counted.claim(userId, question, CountedPrompt.Source.LESSON, otherEssay, java.time.Instant.now());

        useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        verify(mastery).recordEvidence(eq(userId), argThat(List::isEmpty), anySet());
        assertEquals(otherEssay, counted.find(userId, question).orElseThrow().submissionRef());
    }

    @Test void anExaminerGradedEssayThatAlreadyHoldsItsPromptStillWritesTheQuestionPoints() {
        examinerGradedEssayOnAQuestionWithPoint();
        counted.claim(userId, question, CountedPrompt.Source.PRACTICE, essayId, java.time.Instant.now());

        useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.size() == 1), anySet());
    }

    @Test void anAiGradedEssayAnExaminerAlreadyGradedWritesOnlyTheQuestionPointsAndNoCriterionReview() {
        essayQuestionMeasuringItsOwnPoint();
        when(humanOutcomes.resultOf(essayId)).thenReturn(
                Optional.of(new HumanReviewOutcomeRepository.ExaminerResult(new BigDecimal("6.0"), true)));

        var result = useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertTrue(result.countedAsEvidence());
        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.size() == 1
                && questionPoint.equals(rows.getFirst().knowledgePointId())), argThat(points -> points.isEmpty()));
        verify(reviews, never()).insertCriterionPending(any(), any(), any(), any(), argThat(criteria -> !criteria.isEmpty()));
        assertEquals(essayId, counted.find(userId, question).orElseThrow().submissionRef());
    }

    @Test void anAiGradedEssayWithoutAnExaminerResultWritesTheQuestionAndCriterionPointsAndItsReviews() {
        essayQuestionMeasuringItsOwnPoint();

        useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.stream()
                        .map(row -> row.knowledgePointId()).collect(java.util.stream.Collectors.toSet())
                        .equals(Set.of(questionPoint, ta, cc, lr, gra))),
                argThat(points -> points.equals(Set.of(ta, cc, lr, gra))));
        verify(reviews).insertCriterionPending(eq(userId), eq(lessonId), eq(LearningSkill.WRITING), eq("WRITING_CRITERION"),
                argThat(criteria -> criteria.stream().map(FailedWritingCriterion::knowledgePointId)
                        .collect(java.util.stream.Collectors.toSet()).equals(Set.of(gra, lr))));
    }

    /** The essay of the set is a short answer on a question measuring {@code questionPoint}, judged as given. */
    private void shortAnswerJudged(WritingGrade.Judgment judgment) {
        essayQuestionMeasuringItsOwnPoint();
        when(essay.prompt()).thenReturn(new EssayPrompt(essayId, "Prompt", "SHORT", 10, null, null, null, List.of(),
                List.of(questionPoint), question, "PARAGRAPH", 60,
                List.of(new EssayPrompt.ChecklistItem("A", questionPoint, "Does A"))));
        when(essay.grade()).thenReturn(new WritingGrade(List.of(), List.of(), "Summary", null)
                .withTaskKnowledgePointJudgments(List.of(new WritingGrade.KnowledgeJudgment(questionPoint, "P", "Point",
                        judgment, null, null)), List.of(), "chk1")
                .withChecklist(List.of(new WritingGrade.ChecklistJudgment("A", questionPoint, judgment, null, null, null)),
                        "Rewrite."));
    }

    @Test void aShortAnswerNoneOfWhosePointsWasAssessedWritesNoEvidenceAndDoesNotTakeThePrompt() {
        shortAnswerJudged(WritingGrade.Judgment.NOT_ASSESSED);

        useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertTrue(counted.find(userId, question).isEmpty(), "a later essay on the prompt must still be able to count");
        verify(mastery).recordEvidence(eq(userId), argThat(List::isEmpty), anySet());
    }

    @Test void aShortAnswerWithAnAssessedPointWritesItsEvidenceAndTakesThePrompt() {
        shortAnswerJudged(WritingGrade.Judgment.PASS);

        useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertEquals(essayId, counted.find(userId, question).orElseThrow().submissionRef());
        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.size() == 1
                && questionPoint.equals(rows.getFirst().knowledgePointId()) && rows.getFirst().correct()), anySet());
    }

    @Test void wrongWritingChoicesWriteEvidenceButOnlyReadingRaisesAnOrdinaryReview() {
        Item writingOne = choiceItem(UUID.randomUUID(), 0, drilledKp), writingTwo = choiceItem(UUID.randomUUID(), 1, drilledKp);
        Item readingOne = choiceItem(UUID.randomUUID(), 2, readingKp), readingTwo = choiceItem(UUID.randomUUID(), 3, readingKp);
        packageOf(null, writingOne, writingTwo, readingOne, readingTwo);
        catalogKnows(drilledKp, LearningSkill.WRITING, readingKp, LearningSkill.READING);
        when(content.practiceSetAvailability(anyList(), anyList(), eq(3))).thenReturn(Map.of(drilledKp, 3, readingKp, 3));
        when(hearts.lose(eq(userId), anyInt())).thenReturn(new HeartsService.Snapshot(5, 5, null, 5));

        var result = useCase.execute(userId, attemptId, wrongAnswers(writingOne, writingTwo, readingOne, readingTwo));

        assertTrue(result.countedAsEvidence());
        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.size() == 4
                && rows.stream().allMatch(row -> !row.correct())), anySet());
        verify(evidence).append(eq(userId), argThat(rows -> rows.size() == 4
                && rows.stream().filter(row -> drilledKp.equals(row.knowledgePointId())).count() == 2
                && rows.stream().filter(row -> readingKp.equals(row.knowledgePointId())).count() == 2));
        verify(reviews).insertPracticePending(eq(userId), argThat(candidates -> candidates.size() == 1
                && readingKp.equals(candidates.getFirst().knowledgePointId())));
        verify(events).record(argThat(logged -> logged.size() == 4));
        // The error-trap path still sees every wrong objective answer; the filter does not touch it.
        verify(errorTrapEvidence, atLeastOnce()).append(any(), any(), any(), eq(false), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSetOfWritingChoicesWritesEvidenceWithoutAnOrdinaryReview(boolean correct) {
        Item one = choiceItem(UUID.randomUUID(), 0, drilledKp), two = choiceItem(UUID.randomUUID(), 1, drilledKp);
        packageOf("WRITING", one, two);
        catalogKnows(drilledKp, LearningSkill.WRITING, readingKp, LearningSkill.READING);
        when(content.practiceSetAvailability(anyList(), anyList(), eq(3))).thenReturn(Map.of(drilledKp, 3));
        when(hearts.lose(eq(userId), anyInt())).thenReturn(new HeartsService.Snapshot(5, 5, null, 5));

        var command = new SubmitExerciseCommand(UUID.randomUUID(), List.of(one, two).stream().map(item ->
                new SubmitExerciseCommand.Answer(item.questionVersionId(), correct ? "A" : "B")).toList());
        var result = useCase.execute(userId, attemptId, command);

        assertTrue(result.countedAsEvidence());
        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.size() == 2
                && rows.stream().allMatch(row -> drilledKp.equals(row.knowledgePointId())
                        && row.correct() == correct)), anySet());
        verify(evidence).append(eq(userId), argThat(rows -> rows.size() == 2));
        verify(reviews, never()).insertPracticePending(any(), argThat(candidates -> !candidates.isEmpty()));
        verify(events).record(argThat(logged -> logged.size() == 2));
    }

    @Test void aChoiceItemOnAWritingPointDoesNotDropTheEvidenceOfAnEssayInTheSameSet() {
        Item choice = choiceItem(UUID.randomUUID(), 1, drilledKp);
        when(content.getPackageVersion(versionId)).thenReturn(new PackageVersion(versionId, packageId, "PRACTICE_SET",
                null, Map.of(), List.of(new Section(UUID.randomUUID(), "Mixed", "WRITING", null, 0, null, List.of(
                new Item(essayId, 0, "Prompt", null, Map.of("type", "ESSAY"), null, BigDecimal.ONE,
                        List.of(new KnowledgePointMapping(questionPoint, BigDecimal.ONE))), choice)))));
        catalogKnows(drilledKp, LearningSkill.WRITING, questionPoint, LearningSkill.WRITING);
        when(hearts.lose(eq(userId), anyInt())).thenReturn(new HeartsService.Snapshot(5, 5, null, 5));

        useCase.execute(userId, attemptId, wrongAnswers(choice));

        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.stream().map(row -> row.knowledgePointId())
                        .collect(java.util.stream.Collectors.toSet()).equals(Set.of(questionPoint, ta, cc, lr, gra, drilledKp))),
                anySet());
    }

    @Test void anObjectiveAndAnEssayCriterionOnTheSamePointKeepOneMilestoneCandidate() {
        Item choice = choiceItem(UUID.randomUUID(), 1, ta);
        packageOf("WRITING", new Item(essayId, 0, "Prompt", null, Map.of("type", "ESSAY"), null,
                BigDecimal.ONE, List.of()), choice);
        catalogKnows(ta, LearningSkill.WRITING, readingKp, LearningSkill.READING);
        when(hearts.lose(eq(userId), anyInt())).thenReturn(new HeartsService.Snapshot(5, 5, null, 5));

        useCase.execute(userId, attemptId, new SubmitExerciseCommand(UUID.randomUUID(),
                List.of(new SubmitExerciseCommand.Answer(choice.questionVersionId(), "A"))));

        verify(mastery).recordEvidence(eq(userId), argThat(rows -> rows.stream()
                        .filter(row -> ta.equals(row.knowledgePointId())).count() == 2),
                argThat(withoutMilestone -> withoutMilestone.equals(Set.of(cc, lr, gra))));
    }

    private Item choiceItem(UUID questionVersion, int sortOrder, UUID knowledgePoint) {
        return new Item(questionVersion, sortOrder, "Stem", null, Map.of("type", "CHOICE", "correct", "A"), null,
                BigDecimal.ONE, List.of(new KnowledgePointMapping(knowledgePoint, BigDecimal.ONE)));
    }

    /** A set of one section; a null skill leaves the set judged as a whole, as old sets are. */
    private void packageOf(String sectionSkill, Item... items) {
        when(content.getPackageVersion(versionId)).thenReturn(new PackageVersion(versionId, packageId, "PRACTICE_SET",
                null, Map.of(), List.of(new Section(UUID.randomUUID(), "Set", sectionSkill, null, 0, null,
                List.of(items)))));
    }

    private SubmitExerciseCommand wrongAnswers(Item... items) {
        return new SubmitExerciseCommand(UUID.randomUUID(), java.util.Arrays.stream(items)
                .map(item -> new SubmitExerciseCommand.Answer(item.questionVersionId(), "B")).toList());
    }

    private void catalogKnows(UUID first, LearningSkill firstSkill, UUID second, LearningSkill secondSkill) {
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(first, UUID.randomUUID(), true, firstSkill),
                new KnowledgePointCatalogEntry(second, UUID.randomUUID(), true, secondSkill)));
    }

    /** The AI-graded essay of the set is for a question that measures {@code questionPoint}, apart from the rubric points. */
    private void essayQuestionMeasuringItsOwnPoint() {
        when(content.getPackageVersion(versionId)).thenReturn(new PackageVersion(versionId, packageId,
                "PRACTICE_SET", null, Map.of(), List.of(new Section(UUID.randomUUID(), "Essay", "WRITING", null,
                0, null, List.of(new Item(essayId, 0, "Prompt", null, Map.of("type", "ESSAY"), null,
                BigDecimal.ONE, List.of(new KnowledgePointMapping(questionPoint, BigDecimal.ONE))))))));
    }

    /** The essay of the set was sent to an examiner and graded; its question measures knowledge point {@code ta}. */
    private void examinerGradedEssayOnAQuestionWithPoint() {
        when(content.getPackageVersion(versionId)).thenReturn(new PackageVersion(versionId, packageId,
                "PRACTICE_SET", null, Map.of(), List.of(new Section(UUID.randomUUID(), "Essay", "WRITING", null,
                0, null, List.of(new Item(essayId, 0, "Prompt", null, Map.of("type", "ESSAY"), null,
                BigDecimal.ONE, List.of(new KnowledgePointMapping(ta, BigDecimal.ONE))))))));
        when(essay.status()).thenReturn(WritingSubmissionStatus.AWAITING_EXAMINER);
        when(humanOutcomes.resultOf(essayId)).thenReturn(
                Optional.of(new HumanReviewOutcomeRepository.ExaminerResult(new BigDecimal("6.0"), true)));
    }

    private WritingGrade.Criterion criterion(String code, UUID kp, String band) {
        return new WritingGrade.Criterion(code, new BigDecimal(band), List.of(), List.of(), kp);
    }
}
