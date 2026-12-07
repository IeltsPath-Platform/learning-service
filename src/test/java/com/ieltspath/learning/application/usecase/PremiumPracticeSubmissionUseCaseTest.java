package com.ieltspath.learning.application.usecase;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.speaking.service.SpeakingAvailability;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.speaking.service.SpeakingTestQuestions;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.ExaminerEssaySubmission;
import com.ieltspath.learning.application.writing.service.FreeWritingPrompts;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import com.ieltspath.learning.application.speaking.usecase.CreateSpeakingSubmissionUseCase;
import com.ieltspath.learning.application.speaking.usecase.SpeakingExaminerReviewUseCase;
import com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitFreeWritingToExaminerUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitFreeWritingUseCase;

class PremiumPracticeSubmissionUseCaseTest {
    @Test
    void freeWritingSubmissionRejectsTaggedPromptBeforeStartingGrading() {
        var prompts = mock(FreeWritingPrompts.class);
        var flow = mock(EssaySubmissionFlow.class);
        var essays = mock(WritingSubmissionRepository.class);
        var lock = mock(LearnerLock.class);
        var transactionManager = mock(PlatformTransactionManager.class);
        var view = mock(WritingSubmissionViewAssembler.class);
        UUID userId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        UUID packageVersionId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        Item prompt = new Item(questionId, 1, "Write an essay", List.of(), Map.of("type", "ESSAY"), null, null,
                BigDecimal.ONE, List.of());
        when(flow.validate("An essay with words")).thenReturn(4);
        when(essays.findByRequestId(requestId)).thenReturn(Optional.empty());
        when(prompts.resolve(packageVersionId, questionId))
                .thenReturn(new FreeWritingPrompts.ResolvedPrompt(prompt, "PREMIUM_PRACTICE"));
        when(flow.premiumStatus()).thenReturn(false);

        var useCase = new SubmitFreeWritingUseCase(prompts, lock, essays, flow, transactionManager, view);
        LearningRequestException exception = assertThrows(LearningRequestException.class,
                () -> useCase.execute(userId, packageVersionId, questionId, requestId, "An essay with words"));

        assertEquals("PREMIUM_REQUIRED", exception.getCode());
        verifyNoInteractions(lock, transactionManager, view);
    }

    @Test
    void examinerWritingSubmissionRejectsTaggedPromptBeforeStoringEssay() {
        var prompts = mock(FreeWritingPrompts.class);
        var flow = mock(EssaySubmissionFlow.class);
        var essays = mock(WritingSubmissionRepository.class);
        var lock = mock(LearnerLock.class);
        var transactionManager = mock(PlatformTransactionManager.class);
        var view = mock(WritingSubmissionViewAssembler.class);
        var reviews = mock(HumanReviewUseCase.class);
        UUID userId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        UUID packageVersionId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        UUID examinerId = UUID.randomUUID();
        Item prompt = new Item(questionId, 1, "Write an essay", List.of(), Map.of("type", "ESSAY"), null, null,
                BigDecimal.ONE, List.of());
        when(flow.validate("An essay with words")).thenReturn(4);
        when(essays.findByRequestId(requestId)).thenReturn(Optional.empty());
        when(essays.findLatestSentToExaminer(userId, questionId)).thenReturn(Optional.empty());
        when(prompts.resolve(packageVersionId, questionId))
                .thenReturn(new FreeWritingPrompts.ResolvedPrompt(prompt, "PREMIUM_CONTENT"));
        when(flow.premiumStatus()).thenReturn(false);

        var useCase = new SubmitFreeWritingToExaminerUseCase(prompts, lock, essays, flow, reviews, view,
                new ExaminerEssaySubmission(essays, reviews, transactionManager));
        LearningRequestException exception = assertThrows(LearningRequestException.class,
                () -> useCase.execute(userId, packageVersionId, questionId, requestId,
                        "An essay with words", examinerId));

        assertEquals("PREMIUM_REQUIRED", exception.getCode());
        verifyNoInteractions(lock, transactionManager, reviews, view);
    }

    @Test
    void freeSpeakingSubmissionRejectsTaggedTestBeforeOpeningSubmission() {
        var submissions = mock(SpeakingSubmissionRepository.class);
        var questions = mock(SpeakingTestQuestions.class);
        var points = mock(AccessClient.class);
        var lock = mock(LearnerLock.class);
        var settings = mock(SpeakingPracticeSettings.class);
        var availability = mock(SpeakingAvailability.class);
        var transactionManager = mock(PlatformTransactionManager.class);
        UUID packageVersionId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        when(availability.isAvailable()).thenReturn(true);
        when(submissions.findByRequestId(requestId)).thenReturn(Optional.empty());
        when(questions.resolve(packageVersionId, List.of())).thenReturn(
                new SpeakingTestQuestions.Resolved(SpeakingScope.FULL, List.of(), "PREMIUM_PRACTICE"));
        when(points.premium()).thenReturn(false);

        var useCase = new CreateSpeakingSubmissionUseCase(submissions, questions, points, lock, settings,
                availability, mock(SpeakingExaminerReviewUseCase.class), transactionManager);
        LearningRequestException exception = assertThrows(LearningRequestException.class,
                () -> useCase.execute(UUID.randomUUID(), requestId, packageVersionId, List.of(), true));

        assertEquals("PREMIUM_REQUIRED", exception.getCode());
        verifyNoInteractions(lock, transactionManager);
    }

    private static final class ExaminerFixture {
        final SpeakingSubmissionRepository submissions = mock(SpeakingSubmissionRepository.class);
        final SpeakingTestQuestions questions = mock(SpeakingTestQuestions.class);
        final AccessClient points = mock(AccessClient.class);
        final SpeakingAvailability availability = mock(SpeakingAvailability.class);
        final SpeakingExaminerReviewUseCase examinerReviews = mock(SpeakingExaminerReviewUseCase.class);
        final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        final UUID packageVersionId = UUID.randomUUID();
        final UUID requestId = UUID.randomUUID();
        final CreateSpeakingSubmissionUseCase useCase;

        ExaminerFixture() {
            when(transactionManager.getTransaction(any())).thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
            when(submissions.findByRequestId(requestId)).thenReturn(Optional.empty());
            when(submissions.findActive(any())).thenReturn(List.of());
            when(questions.resolve(packageVersionId, List.of())).thenReturn(new SpeakingTestQuestions.Resolved(SpeakingScope.PART,
                    List.of(SpeakingRecording.expected(UUID.randomUUID(), UUID.randomUUID(), 1, 1)), null, "Part 1: Hometown"));
            useCase = new CreateSpeakingSubmissionUseCase(submissions, questions, points, userId -> { },
                    com.ieltspath.learning.application.speaking.service.SpeakingSettingsFixture.enabled(), availability, examinerReviews, transactionManager);
        }
    }

    @Test
    void anExaminerSubmissionNeedsPremiumAndIsRefusedBeforeAnyRecordingIsStored() {
        var fixture = new ExaminerFixture();
        when(fixture.points.premium()).thenReturn(false);

        LearningRequestException exception = assertThrows(LearningRequestException.class, () -> fixture.useCase.execute(
                UUID.randomUUID(), fixture.requestId, fixture.packageVersionId, List.of(), true, SpeakingGradingMode.EXAMINER));

        assertEquals("PREMIUM_REQUIRED", exception.getCode());
        assertEquals(403, exception.getStatus());
        verify(fixture.submissions, never()).save(any());
        verify(fixture.points, never()).balance();
    }

    @Test
    void anUnreadableSubscriptionIsNotTakenForNoPremiumWhenChoosingAnExaminer() {
        var fixture = new ExaminerFixture();
        when(fixture.points.premium()).thenThrow(new AccessUnavailableException(503));

        LearningRequestException exception = assertThrows(LearningRequestException.class, () -> fixture.useCase.execute(
                UUID.randomUUID(), fixture.requestId, fixture.packageVersionId, List.of(), true, SpeakingGradingMode.EXAMINER));

        assertEquals(503, exception.getStatus());
    }

    @Test
    void aPremiumLearnerOpensAnExaminerSubmissionThatCostsNoPointsAndNeedsNoAi() {
        var fixture = new ExaminerFixture();
        UUID user = UUID.randomUUID();
        when(fixture.points.premium()).thenReturn(true);
        when(fixture.availability.isAvailable()).thenReturn(false);

        var result = fixture.useCase.execute(user, fixture.requestId, fixture.packageVersionId, List.of(), true,
                SpeakingGradingMode.EXAMINER);

        assertEquals(0, result.pointCost());
        var saved = org.mockito.ArgumentCaptor.forClass(com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission.class);
        verify(fixture.submissions).save(saved.capture());
        assertEquals(SpeakingGradingMode.EXAMINER, saved.getValue().gradingMode());
        verify(fixture.examinerReviews).requireNoPending(user, fixture.packageVersionId, List.of());
        verify(fixture.points, never()).balance();
    }

    @Test
    void anExaminerSubmissionStillNeedsConsent() {
        var fixture = new ExaminerFixture();

        assertEquals("CONSENT_REQUIRED", assertThrows(LearningRequestException.class, () -> fixture.useCase.execute(
                UUID.randomUUID(), fixture.requestId, fixture.packageVersionId, List.of(), false,
                SpeakingGradingMode.EXAMINER)).getCode());
    }
}
