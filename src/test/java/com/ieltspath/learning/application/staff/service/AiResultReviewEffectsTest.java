package com.ieltspath.learning.application.staff.service;

import com.ieltspath.learning.application.mastery.port.QuestionEventLog.PracticeAnswer;
import com.ieltspath.learning.application.mastery.port.QuestionEventLog;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.EssayRecord;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;

/** An accepted report cancels or releases the reviews its grading raised, and nothing else. */
class AiResultReviewEffectsTest {
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final QuestionEventLog events = mock(QuestionEventLog.class);
    private final ErrorTrapCatalog traps = mock(ErrorTrapCatalog.class);
    private final AiResultReviewEffects effects = new AiResultReviewEffects(reviews, attempts, events, traps);

    private final UUID learner = UUID.randomUUID();
    private final UUID attemptId = UUID.randomUUID();
    private final UUID submitRequest = UUID.randomUUID();
    private final UUID essayQuestion = UUID.randomUUID();
    private final UUID otherQuestion = UUID.randomUUID();
    private final UUID ownPoint = UUID.randomUUID();
    private final UUID sharedPoint = UUID.randomUUID();
    private final EssayPrompt prompt = AiResultReportFixtures.prompt(essayQuestion, List.of(ownPoint, sharedPoint));
    private final UUID trapPoint = UUID.randomUUID();
    private final UUID parentPoint = UUID.randomUUID();

    private WritingSubmission practiceEssay() {
        return AiResultReportFixtures.practiceEssay(learner, attemptId, prompt,
                AiResultReportFixtures.grade(UUID.randomUUID()), 3, UUID.randomUUID());
    }

    private void attemptSubmitted(UUID request) {
        PracticeAttempt attempt = mock(PracticeAttempt.class);
        when(attempt.requestId()).thenReturn(request);
        when(attempts.findOwned(learner, attemptId)).thenReturn(Optional.of(attempt));
    }

    @SuppressWarnings("unchecked")
    private Collection<UUID> releasedPoints() {
        ArgumentCaptor<Collection<UUID>> points = ArgumentCaptor.forClass(Collection.class);
        verify(reviews).releaseBlockingPracticeReviews(eq(learner), eq(attemptId), points.capture());
        return points.getValue();
    }

    @Test
    void anEssayCancelsTheOptionalCriterionReviewsItsGradeRaised() {
        WritingSubmission essay = AiResultReportFixtures.lessonEssay(learner, prompt,
                AiResultReportFixtures.grade(UUID.randomUUID()), 3, UUID.randomUUID());

        effects.apply(learner, new ReportedResult.Writing(essay), Set.of());

        verify(reviews).cancelOptionalCriterionReviewsFrom(learner, essay.id());
        verify(reviews, never()).releaseBlockingPracticeReviews(any(), any(), anyCollection());
        verify(reviews, never()).cancelOptionalErrorPatternReviewsFrom(any(), any(), anyCollection());
    }

    @Test
    void aPracticeEssayThatFailedReleasesTheBlockingReviewsOfItsOwnPointsOnly() {
        attemptSubmitted(submitRequest);
        WritingSubmission essay = practiceEssay();
        // Another failed item of the same set tests sharedPoint too; the essay alone failed ownPoint.
        when(events.practiceAnswersOf(learner, submitRequest)).thenReturn(List.of(
                new PracticeAnswer(essayQuestion, List.of(ownPoint, sharedPoint), false),
                new PracticeAnswer(otherQuestion, List.of(sharedPoint, UUID.randomUUID()), false),
                new PracticeAnswer(UUID.randomUUID(), List.of(ownPoint), true)));

        effects.apply(learner, new ReportedResult.Writing(essay), Set.of());

        assertThat(releasedPoints()).containsExactly(ownPoint);
        verify(reviews).cancelOptionalCriterionReviewsFrom(learner, essay.id());
    }

    @Test
    void aPointOnlyPassedItemsShareIsStillReleased() {
        attemptSubmitted(submitRequest);
        when(events.practiceAnswersOf(learner, submitRequest)).thenReturn(List.of(
                new PracticeAnswer(essayQuestion, List.of(ownPoint, sharedPoint), false),
                new PracticeAnswer(otherQuestion, List.of(sharedPoint), true)));

        effects.apply(learner, new ReportedResult.Writing(practiceEssay()), Set.of());

        assertThat(releasedPoints()).containsExactlyInAnyOrder(ownPoint, sharedPoint);
    }

    @Test
    void aPracticeEssayThatPassedRaisedNoReview() {
        attemptSubmitted(submitRequest);
        when(events.practiceAnswersOf(learner, submitRequest)).thenReturn(List.of(
                new PracticeAnswer(essayQuestion, List.of(ownPoint), true),
                new PracticeAnswer(otherQuestion, List.of(sharedPoint), false)));

        effects.apply(learner, new ReportedResult.Writing(practiceEssay()), Set.of());

        verify(reviews, never()).releaseBlockingPracticeReviews(any(), any(), anyCollection());
    }

    @Test
    void aPracticeEssayOfAnAttemptNotSubmittedYetReleasesNothing() {
        attemptSubmitted(null);

        effects.apply(learner, new ReportedResult.Writing(practiceEssay()), Set.of());

        verifyNoInteractions(events);
        verify(reviews, never()).releaseBlockingPracticeReviews(any(), any(), anyCollection());
    }

    @Test
    void aSpeakingSubmissionCancelsItsCriterionReviewsAndReleasesNoPracticeReview() {
        SpeakingSubmission submission = AiResultReportFixtures.speaking(learner, attemptId,
                SpeakingSubmissionStatus.GRADED, 5, UUID.randomUUID(), essayQuestion);

        effects.apply(learner, new ReportedResult.Speaking(submission), Set.of());

        verify(reviews).cancelOptionalCriterionReviewsFrom(learner, submission.id());
        verify(reviews, never()).releaseBlockingPracticeReviews(any(), any(), anyCollection());
        verifyNoInteractions(events, attempts);
    }

    @Test
    void anAssessmentEssayChangesNoReview() {
        var record = new EssayRecord(UUID.randomUUID(), essayQuestion, "Stem", "GRADED", "{}");

        effects.apply(learner, new ReportedResult.AssessmentEssay(record, null), Set.of(trapPoint));

        verifyNoInteractions(reviews, events, attempts);
    }

    @Test
    void aPracticeEssaysLostTrapEvidenceCancelsTheOptionalErrorPatternReviewOfItsParentFromThatAttempt() {
        when(traps.load()).thenReturn(new com.ieltspath.learning.domain.mastery.vo.ErrorTraps(Map.of(), Map.of(trapPoint, parentPoint), Map.of()));
        attemptSubmitted(submitRequest);
        when(events.practiceAnswersOf(learner, submitRequest)).thenReturn(List.of());

        // The essay point is not a trap point, so only the trap point names a parent.
        effects.apply(learner, new ReportedResult.Writing(practiceEssay()), Set.of(ownPoint, trapPoint));

        verify(reviews).cancelOptionalErrorPatternReviewsFrom(learner, attemptId, Set.of(parentPoint));
    }

    @Test
    void aPracticeSpeakingSubmissionsLostTrapEvidenceCancelsTheErrorPatternReviewOfItsParent() {
        when(traps.load()).thenReturn(new com.ieltspath.learning.domain.mastery.vo.ErrorTraps(Map.of(), Map.of(trapPoint, parentPoint), Map.of()));
        SpeakingSubmission submission = AiResultReportFixtures.speaking(learner, attemptId,
                SpeakingSubmissionStatus.GRADED, 5, UUID.randomUUID(), essayQuestion);

        effects.apply(learner, new ReportedResult.Speaking(submission), Set.of(trapPoint));

        verify(reviews).cancelOptionalErrorPatternReviewsFrom(learner, attemptId, Set.of(parentPoint));
        verify(reviews).cancelOptionalCriterionReviewsFrom(learner, submission.id());
    }

    @Test
    void withoutAnyLostTrapPointOrWithoutAnAttemptNoErrorPatternReviewIsTouched() {
        when(traps.load()).thenReturn(new com.ieltspath.learning.domain.mastery.vo.ErrorTraps(Map.of(), Map.of(trapPoint, parentPoint), Map.of()));
        SpeakingSubmission free = AiResultReportFixtures.speaking(learner, null, SpeakingSubmissionStatus.GRADED, 5,
                UUID.randomUUID(), essayQuestion);
        WritingSubmission lessonEssay = AiResultReportFixtures.lessonEssay(learner, prompt,
                AiResultReportFixtures.grade(UUID.randomUUID()), 3, UUID.randomUUID());
        SpeakingSubmission practice = AiResultReportFixtures.speaking(learner, attemptId, SpeakingSubmissionStatus.GRADED,
                5, UUID.randomUUID(), essayQuestion);

        effects.apply(learner, new ReportedResult.Speaking(free), Set.of(trapPoint));
        effects.apply(learner, new ReportedResult.Writing(lessonEssay), Set.of(trapPoint));
        effects.apply(learner, new ReportedResult.Speaking(practice), Set.of(ownPoint));

        verify(reviews, never()).cancelOptionalErrorPatternReviewsFrom(any(), any(), anyCollection());
    }
}
