package com.ieltspath.learning.application.practice.usecase;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.shared.port.LearningContentClient.*;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.review.service.ReviewRule.ReviewCandidate;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
import com.ieltspath.learning.application.practice.service.FreePracticeSubmission;
import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.service.CriterionReviewCompletion;
import com.ieltspath.learning.application.review.service.TrapReviewCompletion;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.writing.service.WritingCriterionReviews;
import com.ieltspath.learning.domain.gamification.vo.GamificationSummary;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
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
    private final com.ieltspath.learning.application.practice.service.PracticeAnswerSources answerSources =
            new com.ieltspath.learning.application.practice.service.PracticeAnswerSources(essays, speaking,
                    mock(com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository.class),
                    com.ieltspath.learning.application.speaking.service.SpeakingSettingsFixture.enabled());
    private final SubmitPracticeAttemptUseCase useCase = new SubmitPracticeAttemptUseCase(lock, access, content,
            attempts, reviews, evidence, progress,
            new com.ieltspath.learning.application.practice.service.PracticeReviewPlanner(reviews, mistakes, evidence, content),
            answerSources, events, mastery, freePractice, gamification,
            hearts, criterionReviews, errorTrapEvidence,
            mock(org.springframework.transaction.PlatformTransactionManager.class),
            mock(TrapReviewCompletion.class),
            new CriterionReviewCompletion(criterionReviews, lock,
                    mock(org.springframework.transaction.PlatformTransactionManager.class)));
    private final UUID userId = UUID.randomUUID(), lessonId = UUID.randomUUID(), attemptId = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID(), versionId = UUID.randomUUID(), essayId = UUID.randomUUID();
    private final UUID ta = UUID.randomUUID(), cc = UUID.randomUUID(), lr = UUID.randomUUID(), gra = UUID.randomUUID();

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
        WritingSubmission essay = mock(WritingSubmission.class);
        when(essay.id()).thenReturn(essayId);
        when(essay.status()).thenReturn(WritingSubmissionStatus.GRADED);
        when(essay.passed()).thenReturn(false);
        when(essay.prompt()).thenReturn(new EssayPrompt(essayId, "Prompt", "TASK_1", 150, new BigDecimal("5.5"),
                "Chart facts", null, List.of(), List.of()));
        when(essay.grade()).thenReturn(new WritingGrade(List.of(criterion("TA", ta, "5.5"),
                criterion("CC", cc, "5.5"), criterion("LR", lr, "5.0"), criterion("GRA", gra, "4.5")),
                List.of(), "Summary", new BigDecimal("5.0")));
        when(essays.latestForPractice(userId, attemptId)).thenReturn(Map.of(essayId, essay));
        when(content.practiceSetAvailability(anyList(), anyList(), eq(3))).thenReturn(Map.of(lr, 3, gra, 3));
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

    private WritingGrade.Criterion criterion(String code, UUID kp, String band) {
        return new WritingGrade.Criterion(code, new BigDecimal(band), List.of(), List.of(), kp);
    }
}
