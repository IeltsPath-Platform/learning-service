package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.application.writing.port.HumanReviewClient.CreateSpeakingReview;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpeakingExaminerReviewUseCaseTest {
    private static final Instant NOW = Instant.parse("2026-12-02T07:00:00Z");

    private final SpeakingSubmissionRepository submissions = mock(SpeakingSubmissionRepository.class);
    private final SpeakingHumanReviewRequestRepository requests = mock(SpeakingHumanReviewRequestRepository.class);
    private final HumanReviewClient client = mock(HumanReviewClient.class);
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final UUID user = UUID.randomUUID();
    private final UUID examiner = UUID.randomUUID();
    private final UUID packageVersion = UUID.randomUUID();
    private SpeakingSubmissionRepository store;
    private SpeakingExaminerReviewUseCase useCase;

    @BeforeEach
    void setUp() {
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(content.getActiveRubric("SPEAKING")).thenReturn(new LearningContentClient.Rubric("IELTS_SPEAKING", "SPEAKING", 3,
                null, List.of(), List.of()));
        when(client.consumeCredit(any())).thenReturn(new HumanReviewClient.CreditCharge(3, true));
        useCase = new SpeakingExaminerReviewUseCase(submissions, requests, client, content, userId -> { }, transactions);
    }

    private SpeakingSubmission uploaded(SpeakingGradingMode mode, boolean allRecordings) {
        UUID q1 = UUID.randomUUID();
        UUID q2 = UUID.randomUUID();
        SpeakingSubmission submission = SpeakingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), packageVersion,
                SpeakingScope.PART, 0, NOW, List.of(SpeakingRecording.expected(q1, UUID.randomUUID(), 1, 1, "Do you work or study?"),
                        SpeakingRecording.expected(q2, UUID.randomUUID(), 1, 2, "")), NOW)
                .withTestTitle("Part 1: Hometown").withGradingMode(mode);
        submission.attachRecording(q1, 1, "practice/" + user + "/a/part1_q01.wav", "audio/wav", 32000, 12_000, NOW);
        if (allRecordings) submission.attachRecording(q2, 1, "practice/" + user + "/a/part1_q02.wav", "audio/wav", 32000, 9_000, NOW);
        when(submissions.findOwned(submission.id(), user)).thenReturn(Optional.of(submission));
        when(submissions.findForUpdate(submission.id())).thenReturn(Optional.of(submission));
        when(requests.findReviewId(submission.id())).thenReturn(Optional.empty());
        return submission;
    }

    @Test
    void handsTheAnswerToTheChosenExaminerAndSpendsOneCredit() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, true);
        UUID review = UUID.randomUUID();
        when(client.createSpeakingReview(any())).thenReturn(review);

        SpeakingSubmissionResult result = useCase.send(user, submission.id(), examiner);

        assertEquals(SpeakingSubmissionStatus.AWAITING_EXAMINER, result.status());
        verify(submissions).save(submission);
        verify(client).consumeCredit(submission.id());
        ArgumentCaptor<CreateSpeakingReview> request = ArgumentCaptor.forClass(CreateSpeakingReview.class);
        verify(client).createSpeakingReview(request.capture());
        assertEquals(examiner, request.getValue().examinerId());
        assertEquals(submission.id(), request.getValue().sourceSubmissionId());
        assertEquals("Part 1: Hometown", request.getValue().promptStem());
        assertEquals("PRACTICE", request.getValue().source());
        assertEquals("IELTS_SPEAKING", request.getValue().rubricCode());
        assertEquals(List.of("Do you work or study?", "Part 1, câu 2"),
                request.getValue().recordings().stream().map(HumanReviewClient.SpeakingRecording::question).toList());
        assertEquals(List.of(12_000L, 9_000L),
                request.getValue().recordings().stream().map(HumanReviewClient.SpeakingRecording::durationMs).toList());
        verify(requests).insert(submission.id(), user, review);
    }

    @Test
    void anAnswerOfALessonsPracticeAttemptReachesTheExaminerAsALessonAnswer() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, true)
                .forPracticeAttempt(UUID.randomUUID(), UUID.randomUUID());
        when(client.createSpeakingReview(any())).thenReturn(UUID.randomUUID());

        useCase.send(user, submission.id(), examiner);

        ArgumentCaptor<CreateSpeakingReview> request = ArgumentCaptor.forClass(CreateSpeakingReview.class);
        verify(client).createSpeakingReview(request.capture());
        assertEquals("LESSON", request.getValue().source());
    }

    @Test
    void sendingAgainNeitherSpendsAnotherCreditNorMakesAnotherReview() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, true);
        when(requests.findReviewId(submission.id())).thenReturn(Optional.of(UUID.randomUUID()));
        when(client.fetchReview(any(), any())).thenReturn(new HumanReviewClient.Review(UUID.randomUUID(), "PENDING", null,
                null, null, null, null, examiner));

        useCase.send(user, submission.id(), examiner);

        verify(client, never()).consumeCredit(any());
        verify(client, never()).createSpeakingReview(any());
    }

    @Test
    void aRefusalGivesTheCreditBackAndLeavesTheAnswerToSendToAnotherExaminer() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, true);
        when(client.createSpeakingReview(any())).thenThrow(new LearningRequestException(409, "EXAMINER_UNAVAILABLE", "Đầy."));

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.send(user, submission.id(), examiner));

        assertEquals("EXAMINER_UNAVAILABLE", refused.getCode());
        verify(client).refundCredit(submission.id());
        assertEquals(SpeakingSubmissionStatus.AWAITING_EXAMINER, submission.status());
        verify(requests, never()).insert(any(), any(), any());
    }

    @Test
    void noCreditLeftIsRefusedBeforeAnyReviewIsMade() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, true);
        when(client.consumeCredit(any())).thenThrow(new LearningRequestException(402, "HUMAN_GRADING_CREDIT_REQUIRED", "Hết lượt."));

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.send(user, submission.id(), examiner));

        assertEquals(402, refused.getStatus());
        verify(client, never()).createSpeakingReview(any());
    }

    @Test
    void anAnswerGradedByTheAiCannotBeSentToAnExaminer() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.AI, true);

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.send(user, submission.id(), examiner));

        assertEquals("NOT_EXAMINER_SUBMISSION", refused.getCode());
        verify(client, never()).consumeCredit(any());
    }

    @Test
    void everyQuestionNeedsItsRecordingBeforeTheAnswerIsSent() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, false);

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.send(user, submission.id(), examiner));

        assertEquals("SPEAKING_RECORDINGS_MISSING", refused.getCode());
        verify(client, never()).consumeCredit(any());
    }

    @Test
    void anExaminerIsRequired() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, true);

        assertEquals("EXAMINER_REQUIRED", assertThrows(LearningRequestException.class,
                () -> useCase.send(user, submission.id(), null)).getCode());
    }

    @Test
    void anotherLearnerCannotSendTheAnswer() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, true);

        assertEquals(404, assertThrows(LearningRequestException.class,
                () -> useCase.send(UUID.randomUUID(), submission.id(), examiner)).getStatus());
    }

    @Test
    void aNewAnswerForATestWhoseLastAnswerStillWaitsIsRefusedUntilThatReviewIsOver() {
        SpeakingSubmission waiting = uploaded(SpeakingGradingMode.EXAMINER, true);
        waiting.awaitExaminer(NOW);
        UUID review = UUID.randomUUID();
        when(submissions.findAwaitingExaminer(user, packageVersion)).thenReturn(List.of(waiting));
        when(requests.findReviewId(waiting.id())).thenReturn(Optional.of(review));
        when(client.fetchReview(review, user)).thenReturn(new HumanReviewClient.Review(review, "PENDING", null, null, null,
                null, null, examiner));

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.requireNoPending(user, packageVersion, List.of()));
        assertEquals("EXAMINER_REVIEW_PENDING", refused.getCode());
        assertEquals(409, refused.getStatus());

        when(client.fetchReview(review, user)).thenReturn(new HumanReviewClient.Review(review, "DONE", null, null, null,
                null, null, examiner));
        useCase.requireNoPending(user, packageVersion, List.of());
    }

    @Test
    void aPendingAnswerOnlyBlocksTheSamePartsOfTheTest() {
        SpeakingSubmission waiting = uploaded(SpeakingGradingMode.EXAMINER, true);
        waiting.awaitExaminer(NOW);
        UUID review = UUID.randomUUID();
        when(submissions.findAwaitingExaminer(user, packageVersion)).thenReturn(List.of(waiting));
        when(requests.findReviewId(waiting.id())).thenReturn(Optional.of(review));
        when(client.fetchReview(review, user)).thenReturn(new HumanReviewClient.Review(review, "PENDING", null, null, null,
                null, null, examiner));

        useCase.requireNoPending(user, packageVersion, List.of(UUID.randomUUID()));

        UUID sameSection = waiting.recordings().getFirst().sectionId();
        assertThrows(LearningRequestException.class, () -> useCase.requireNoPending(user, packageVersion, List.of(sameSection)));
    }

    @Test
    void cancellingClosesTheReviewThenGivesTheCreditBack() {
        UUID review = UUID.randomUUID();
        UUID submission = UUID.randomUUID();
        when(requests.findSubmissionId(review, user)).thenReturn(Optional.of(submission));
        HumanReviewClient.Review cancelled = new HumanReviewClient.Review(review, "CANCELLED", null, null, null, null, null, examiner);
        when(client.cancelReview(review)).thenReturn(cancelled);

        assertEquals(cancelled, useCase.cancel(user, review));

        verify(client).refundCredit(submission);
    }

    @Test
    void cancellingSomeoneElsesReviewIsNotFound() {
        UUID review = UUID.randomUUID();
        when(requests.findSubmissionId(review, user)).thenReturn(Optional.empty());

        assertEquals("NO_HUMAN_REVIEW", assertThrows(LearningRequestException.class, () -> useCase.cancel(user, review)).getCode());
        verify(client, never()).cancelReview(any());
    }

    @Test
    void theModelAnswerOfAnOwnSubmissionIsAskedForByItsReviewAndSomeoneElsesIsNotFound() {
        SpeakingSubmission submission = uploaded(SpeakingGradingMode.EXAMINER, true);
        UUID review = UUID.randomUUID();
        when(requests.findReviewId(submission.id())).thenReturn(Optional.of(review));
        when(client.modelAnswerUrl(review, 1)).thenReturn(new HumanReviewClient.AudioUrl("https://signed.example/model", 900));

        assertEquals("https://signed.example/model", useCase.modelAnswerUrl(user, submission.id(), 1).url());

        UUID stranger = UUID.randomUUID();
        assertThrows(RuntimeException.class, () -> useCase.modelAnswerUrl(stranger, submission.id(), 1));
        verify(client, times(1)).modelAnswerUrl(any(), anyInt());
    }
}
