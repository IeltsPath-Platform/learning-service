package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.speaking.service.SpeakingExaminerGrades;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CreateLessonSpeakingSubmissionUseCaseTest {
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final SpeakingSubmissionRepository submissions = mock(SpeakingSubmissionRepository.class);
    private final PracticeAccess access = mock(PracticeAccess.class);
    private final CreateSpeakingSubmissionUseCase create = mock(CreateSpeakingSubmissionUseCase.class);
    private final CreateLessonSpeakingSubmissionUseCase useCase =
            new CreateLessonSpeakingSubmissionUseCase(attempts, submissions, access, create);
    private final UUID userId = UUID.randomUUID(), attemptId = UUID.randomUUID(), lessonId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID(), requestId = UUID.randomUUID();
    private PracticeAttempt attempt;

    @BeforeEach
    void setup() {
        attempt = mock(PracticeAttempt.class);
        when(attempts.findOwned(userId, attemptId)).thenReturn(Optional.of(attempt));
        when(attempt.origin()).thenReturn(PracticeOrigin.LESSON);
        when(attempt.lessonId()).thenReturn(lessonId);
        when(attempt.packageVersionId()).thenReturn(versionId);
        when(submissions.findByRequestId(requestId)).thenReturn(Optional.empty());
        when(submissions.findLatestForAttempt(userId, attemptId)).thenReturn(Optional.empty());
    }

    private static void rejects(Runnable call, int status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(LearningRequestException.class, exception -> {
            assertThat(exception.getStatus()).isEqualTo(status);
            assertThat(exception.getCode()).isEqualTo(code);
        });
    }

    @Test
    void opensTheSubmissionWithTheLessonAndTheAttemptOfThePracticeSet() {
        useCase.execute(userId, attemptId, requestId, true);

        verify(access).require(userId, lessonId);
        verify(create).executeForAttempt(userId, requestId, versionId, lessonId, attemptId, true, SpeakingGradingMode.AI);
    }

    @Test
    void anAnswerForAnExaminerIsOpenedInExaminerMode() {
        useCase.execute(userId, attemptId, requestId, true, SpeakingGradingMode.EXAMINER);

        verify(create).executeForAttempt(userId, requestId, versionId, lessonId, attemptId, true, SpeakingGradingMode.EXAMINER);
    }

    @Test
    void anAttemptThatIsNotTheLearnersIsNotFound() {
        when(attempts.findOwned(userId, attemptId)).thenReturn(Optional.empty());

        rejects(() -> useCase.execute(userId, attemptId, requestId, true), 404, "NOT_FOUND");
        verify(create, never()).executeForAttempt(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
    }

    private SpeakingSubmission waitingForExaminer(UUID submissionId) {
        SpeakingSubmission waiting = mock(SpeakingSubmission.class);
        when(waiting.id()).thenReturn(submissionId);
        when(waiting.status()).thenReturn(SpeakingSubmissionStatus.AWAITING_EXAMINER);
        when(submissions.findLatestForAttempt(userId, attemptId)).thenReturn(Optional.of(waiting));
        return waiting;
    }

    @Test
    void anUncertainExaminerDeliveryStillHoldsTheAnswer() {
        UUID id = UUID.randomUUID();
        waitingForExaminer(id);
        var sends = mock(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.class);
        when(sends.find(id)).thenReturn(Optional.of(new com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.Send(
                id, userId, "SPEAKING", java.time.LocalDate.now(), 3)));
        useCase.setFallbackSends(sends);
        rejects(() -> useCase.execute(userId, attemptId, requestId, true), 409, "EXAMINER_REVIEW_PENDING");
        verify(create, never()).executeForAttempt(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
    }

    @Test
    void anAnswerStillWithItsExaminerBlocksAnotherAnswerOfTheSameAttempt() {
        UUID waiting = UUID.randomUUID();
        waitingForExaminer(waiting);
        SpeakingExaminerReviewUseCase examinerReviews = mock(SpeakingExaminerReviewUseCase.class);
        SpeakingExaminerGrades grades = mock(SpeakingExaminerGrades.class);
        when(grades.isGraded(waiting)).thenReturn(false);
        when(examinerReviews.reviewStatus(userId, waiting)).thenReturn(Optional.of("PENDING"));
        useCase.setExaminer(examinerReviews, grades);

        rejects(() -> useCase.execute(userId, attemptId, requestId, true), 409, "EXAMINER_REVIEW_PENDING");
        rejects(() -> useCase.execute(userId, attemptId, requestId, true, SpeakingGradingMode.EXAMINER), 409,
                "EXAMINER_REVIEW_PENDING");
    }

    @Test
    void anAnswerTheExaminerHasGradedIsAGradeAlready() {
        UUID waiting = UUID.randomUUID();
        waitingForExaminer(waiting);
        SpeakingExaminerReviewUseCase examinerReviews = mock(SpeakingExaminerReviewUseCase.class);
        SpeakingExaminerGrades grades = mock(SpeakingExaminerGrades.class);
        when(grades.isGraded(waiting)).thenReturn(true);
        useCase.setExaminer(examinerReviews, grades);

        rejects(() -> useCase.execute(userId, attemptId, requestId, true), 409, "SPEAKING_ALREADY_GRADED");
    }

    @Test
    void aCancelledOrNeverSentExaminerRequestFreesTheAttemptForANewAnswer() {
        UUID waiting = UUID.randomUUID();
        waitingForExaminer(waiting);
        SpeakingExaminerReviewUseCase examinerReviews = mock(SpeakingExaminerReviewUseCase.class);
        SpeakingExaminerGrades grades = mock(SpeakingExaminerGrades.class);
        when(examinerReviews.reviewStatus(userId, waiting)).thenReturn(Optional.of("CANCELLED"), Optional.empty());
        useCase.setExaminer(examinerReviews, grades);

        useCase.execute(userId, attemptId, requestId, true);
        useCase.execute(userId, attemptId, requestId, true);

        verify(create, org.mockito.Mockito.times(2))
                .executeForAttempt(userId, requestId, versionId, lessonId, attemptId, true, SpeakingGradingMode.AI);
    }

    @Test
    void aSubmittedAttemptTakesNoMoreAnswers() {
        when(attempt.submitted()).thenReturn(true);

        rejects(() -> useCase.execute(userId, attemptId, requestId, true), 409, "ATTEMPT_SUBMITTED");
    }

    @Test
    void freePracticeHasNoRecordedAnswer() {
        when(attempt.origin()).thenReturn(PracticeOrigin.FREE);

        rejects(() -> useCase.execute(userId, attemptId, requestId, true), 409, "FREE_PRACTICE_SPEAKING_UNSUPPORTED");
    }

    @Test
    void anAttemptThatAlreadyHasAGradedAnswerMustBeStartedAgain() {
        SpeakingSubmission graded = mock(SpeakingSubmission.class);
        when(graded.status()).thenReturn(SpeakingSubmissionStatus.GRADED);
        when(submissions.findLatestForAttempt(userId, attemptId)).thenReturn(Optional.of(graded));

        rejects(() -> useCase.execute(userId, attemptId, requestId, true), 409, "SPEAKING_ALREADY_GRADED");
    }

    @Test
    void sendingTheSameRequestAgainReturnsTheSubmissionEvenOnceItIsGraded() {
        SpeakingSubmission graded = mock(SpeakingSubmission.class);
        when(graded.status()).thenReturn(SpeakingSubmissionStatus.GRADED);
        when(submissions.findLatestForAttempt(userId, attemptId)).thenReturn(Optional.of(graded));
        when(submissions.findByRequestId(requestId)).thenReturn(Optional.of(graded));

        useCase.execute(userId, attemptId, requestId, true);

        verify(create).executeForAttempt(userId, requestId, versionId, lessonId, attemptId, true, SpeakingGradingMode.AI);
    }
}
