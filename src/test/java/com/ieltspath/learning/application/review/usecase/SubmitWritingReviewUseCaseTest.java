package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.gamification.service.GamificationRecorder;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.command.SubmitReviewCommand;
import com.ieltspath.learning.application.review.port.ReviewSubmissionLog;
import com.ieltspath.learning.application.review.result.ReviewSubmissionResult;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SubmitWritingReviewUseCaseTest {
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final ReviewSubmissionLog submissions = mock(ReviewSubmissionLog.class);
    private final WritingMasteryCounting counting = mock(WritingMasteryCounting.class);
    private final QuestionEvents questionEvents = mock(QuestionEvents.class);
    private final MasteryProfileUpdater profiles = mock(MasteryProfileUpdater.class);
    private final PracticeProgress practice = mock(PracticeProgress.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);

    private final UUID user = UUID.randomUUID();
    private final UUID reviewId = UUID.randomUUID();
    private final UUID lessonId = UUID.randomUUID();
    private final UUID point = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID questionVersionId = UUID.randomUUID();
    private final UUID questionId = UUID.randomUUID();
    private final UUID setId = UUID.randomUUID();
    private SubmitWritingReviewUseCase useCase;
    private PracticeAttempt attempt;
    private WritingSubmission essay;

    @BeforeEach
    void setUp() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        useCase = new SubmitWritingReviewUseCase(mock(LearnerLock.class), content, reviews, attempts, essays, evidence,
                submissions, counting, questionEvents, profiles, mock(GamificationRecorder.class), practice, manager);
        Item item = new Item(questionVersionId, 1, "Write one sentence about your day.", null,
                Map.of("type", "ESSAY", "task", "SHORT", "minWords", 5, "maxWords", 30), null, null, BigDecimal.ONE,
                List.of(), null, List.of(), questionId);
        when(content.getPackageVersion(versionId)).thenReturn(new PackageVersion(versionId, packageId, "PRACTICE_SET",
                null, Map.of(), List.of(new LearningContentClient.Section(UUID.randomUUID(), "Write", "WRITING", null, 1,
                null, List.of(item)))));
        attempt = PracticeAttempt.startFree(UUID.randomUUID(), user, point, Set.of(LearningSkill.WRITING), packageId,
                versionId, Instant.now());
        when(attempts.findOpen(user, packageId, com.ieltspath.learning.domain.practice.vo.PracticeOrigin.FREE))
                .thenReturn(Optional.of(attempt));
        when(counting.claim(eq(user), eq(questionId), eq(CountedPrompt.Source.PRACTICE), any())).thenReturn(true);
    }

    private ReviewItem review(ReviewStage stage, int failedSets, boolean blocking) {
        ReviewItem review = ReviewItem.restore(reviewId, user, point, lessonId, ReviewStatus.PENDING,
                new ReviewSet(setId, packageId, versionId), failedSets, LearningSkill.WRITING, stage, null, 0,
                "WRITING_CRITERION", blocking);
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(review));
        return review;
    }

    private void gradedEssay(WritingGrade.Judgment judgment) {
        essay = mock(WritingSubmission.class);
        UUID essayId = UUID.randomUUID();
        when(essay.id()).thenReturn(essayId);
        when(essay.passed()).thenReturn(judgment == WritingGrade.Judgment.PASS);
        when(essay.prompt()).thenReturn(new EssayPrompt(questionVersionId, "Write one sentence", "SHORT", 5, null, null, null,
                List.of(), List.of(point), questionId));
        var checklist = new WritingGrade.ChecklistJudgment("AGREE", point, judgment, "I has a dog", "Agreement", "I have a dog");
        var knowledge = new WritingGrade.KnowledgeJudgment(point, "AGREE", "Agreement", judgment, "I has a dog",
                "Agreement");
        when(essay.grade()).thenReturn(new WritingGrade(List.of(), List.of(), "ok", null)
                .withTaskKnowledgePointJudgments(List.of(knowledge), List.of(), "chk1")
                .withChecklist(List.of(checklist), "I have a dog."));
        when(essays.firstGradedForPractice(user, attempt.id(), questionVersionId)).thenReturn(Optional.of(essay));
    }

    private SubmitReviewCommand command() {
        return new SubmitReviewCommand(setId, UUID.randomUUID(), List.of());
    }

    @Test
    void aPassedFirstEssayClosesTheReviewAndCountsAsPracticeEvidence() {
        ReviewItem review = review(ReviewStage.PRACTICE, 0, true);
        gradedEssay(WritingGrade.Judgment.PASS);

        ReviewSubmissionResult result = useCase.execute(user, reviewId, command());

        assertEquals("DONE", result.reviewStatus());
        assertTrue(result.setPassed());
        // Keyed by the essay, the only key an accepted AI-result report can recompute for an attempt never submitted as a set.
        verify(evidence).append(eq(user), argThat(rows -> rows.size() == 1 && rows.getFirst().correct()
                && point.equals(rows.getFirst().knowledgePointId())
                && rows.getFirst().source() == EvidenceSource.PRACTICE_SET
                && LessonEvidenceReference.forWriting(essay.id(), point).equals(rows.getFirst().sourceReferenceId())));
        verify(questionEvents).record(anyList());
        verify(reviews).save(review);
        verify(submissions).save(eq(setId), any());
        verify(practice).refreshPassForLesson(eq(user), eq(lessonId), anyList());
    }

    @Test
    void aFailedEssayWritesWrongEvidenceAndSendsTheLearnerBackToTheReminder() {
        ReviewItem review = review(ReviewStage.PRACTICE, 0, true);
        gradedEssay(WritingGrade.Judgment.FAIL);

        ReviewSubmissionResult result = useCase.execute(user, reviewId, command());

        assertEquals("PENDING", result.reviewStatus());
        assertFalse(result.setPassed());
        assertEquals("THEORY", result.stage());
        assertEquals(1, result.failedSets());
        assertEquals(Boolean.TRUE, result.blocking());
        verify(evidence).append(eq(user), argThat(rows -> rows.size() == 1 && !rows.getFirst().correct()));
        verify(reviews).save(review);
        verify(practice, never()).refreshPassForLesson(any(), any(), anyList());
    }

    @Test
    void theSecondFailedPromptMakesABlockingReviewOptionalAndRefreshesThePractice() {
        review(ReviewStage.PRACTICE, 1, true);
        gradedEssay(WritingGrade.Judgment.FAIL);

        ReviewSubmissionResult result = useCase.execute(user, reviewId, command());

        assertEquals("PENDING", result.reviewStatus());
        assertEquals(2, result.failedSets());
        assertEquals(Boolean.FALSE, result.blocking());
        verify(practice).refreshPassForLesson(eq(user), eq(lessonId), anyList());
    }

    @Test
    void anOptionalReviewThatFailsItsSecondPromptIsSkipped() {
        review(ReviewStage.PRACTICE, 1, false);
        gradedEssay(WritingGrade.Judgment.FAIL);

        assertEquals("SKIPPED", useCase.execute(user, reviewId, command()).reviewStatus());
    }

    @Test
    void aPromptThatAnotherEssayAlreadyCountedStillDecidesTheReviewButWritesNoEvidence() {
        review(ReviewStage.PRACTICE, 0, true);
        gradedEssay(WritingGrade.Judgment.PASS);
        when(counting.claim(eq(user), eq(questionId), eq(CountedPrompt.Source.PRACTICE), any())).thenReturn(false);

        ReviewSubmissionResult result = useCase.execute(user, reviewId, command());

        assertEquals("DONE", result.reviewStatus());
        verify(evidence, never()).append(any(), anyList());
        verify(profiles, never()).recordEvidence(any(), anyList(), any());
        verify(questionEvents).record(anyList());
    }

    @Test
    void anEssayNotGradedYetIsRefusedAndNothingIsStored() {
        review(ReviewStage.PRACTICE, 0, true);
        when(essays.firstGradedForPractice(user, attempt.id(), questionVersionId)).thenReturn(Optional.empty());

        var error = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command()));

        assertEquals(409, error.getStatus());
        assertEquals("ESSAY_NOT_GRADED", error.getCode());
        verify(reviews, never()).save(any());
        verify(submissions, never()).save(any(), any());
    }

    @Test
    void theReminderMustBeReadBeforeAnEssayCanDecideTheReview() {
        review(ReviewStage.THEORY, 1, true);

        var error = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command()));

        assertEquals("THEORY_REQUIRED", error.getCode());
    }

    @Test
    void multipleChoiceAnswersAreRefused() {
        review(ReviewStage.PRACTICE, 0, true);
        var withAnswers = new SubmitReviewCommand(setId, UUID.randomUUID(),
                List.of(new SubmitExerciseCommand.Answer(UUID.randomUUID(), "A")));

        var error = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, withAnswers));

        assertEquals(422, error.getStatus());
        assertEquals("INVALID_ANSWERS", error.getCode());
    }

    @Test
    void aSetThatIsNotTheOpenOneIsClosed() {
        review(ReviewStage.PRACTICE, 0, true);

        var error = assertThrows(LearningRequestException.class,
                () -> useCase.execute(user, reviewId, new SubmitReviewCommand(UUID.randomUUID(), UUID.randomUUID(), List.of())));

        assertEquals("REVIEW_SET_CLOSED", error.getCode());
    }

    @Test
    void aRepeatedRequestReturnsTheStoredResultWithoutWritingAgain() {
        review(ReviewStage.PRACTICE, 0, true);
        var stored = new ReviewSubmissionResult("DONE", true, List.of(), null, "PRACTICE", 0, false, null);
        SubmitReviewCommand command = command();
        when(submissions.find(command.requestId())).thenReturn(Optional.of(
                new ReviewSubmissionLog.Stored(user, reviewId, setId, stored)));

        assertEquals(stored, useCase.execute(user, reviewId, command));

        verify(reviews, never()).save(any());
        verify(evidence, never()).append(any(), anyList());
    }

    @Test
    void aRequestIdUsedForAnotherReviewIsAConflict() {
        review(ReviewStage.PRACTICE, 0, true);
        SubmitReviewCommand command = command();
        when(submissions.find(command.requestId())).thenReturn(Optional.of(new ReviewSubmissionLog.Stored(user,
                UUID.randomUUID(), setId, new ReviewSubmissionResult("DONE", true, List.of(), null, "PRACTICE", 0))));

        var error = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command));

        assertEquals("REQUEST_CONFLICT", error.getCode());
    }

    @Test
    void anotherLearnersReviewIsNotFound() {
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.empty());

        var error = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command()));

        assertEquals(404, error.getStatus());
    }
}
