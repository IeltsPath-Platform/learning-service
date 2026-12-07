package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.review.result.ReviewResult;
import com.ieltspath.learning.application.review.service.WritingReviewSets;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PracticeSet;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GetWritingReviewUseCaseTest {
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final WritingReviewSets sets = mock(WritingReviewSets.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final UUID user = UUID.randomUUID();
    private final UUID reviewId = UUID.randomUUID();
    private final UUID lessonId = UUID.randomUUID();
    private final UUID point = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final GetWritingReviewUseCase useCase;

    GetWritingReviewUseCaseTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        useCase = new GetWritingReviewUseCase(content, mock(LearnerLock.class), reviews, sets, manager);
    }

    private ReviewItem review(ReviewStatus status, ReviewStage stage, ReviewSet open, int failedSets, boolean blocking) {
        return ReviewItem.restore(reviewId, user, point, lessonId, status, open, failedSets, LearningSkill.WRITING, stage,
                null, 0, "WRITING_CRITERION", blocking);
    }

    private WritingReviewSets.Prompt prompt() {
        return new WritingReviewSets.Prompt(new PracticeSet(packageId, versionId, "PS-WR-1", 1, 1),
                new PackageVersion(versionId, packageId, "PRACTICE_SET", null, Map.of(), List.of()));
    }

    private PracticeAttempt attempt() {
        return PracticeAttempt.startFree(UUID.randomUUID(), user, point, Set.of(LearningSkill.WRITING), packageId,
                versionId, Instant.now());
    }

    private static ReviewResult.FailedSentence failedSentence() {
        return new ReviewResult.FailedSentence("I has a dog", "Subject-verb agreement", "I have a dog");
    }

    @Test
    void aFreshReviewOpensWithTheReminderAndTheLearnersOwnFailedSentence() {
        ReviewItem fresh = review(ReviewStatus.PENDING, ReviewStage.PRACTICE, null, 0, true);
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(fresh));
        when(sets.nextPrompt(user, point)).thenReturn(Optional.of(prompt()));
        when(sets.failedSentence(any(), any())).thenReturn(Optional.of(failedSentence()));

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals("THEORY", result.stage());
        assertEquals("WRITING_CRITERION", result.triggerKind());
        assertEquals("I has a dog", result.writing().failedSentence().excerpt());
        assertNull(result.writing().attempt());
        assertNull(result.set());
        assertEquals(ReviewItem.WRITING_FAILED_PROMPT_LIMIT, result.maxFailedSets());
        assertEquals(ReviewStage.THEORY, fresh.stage());
        verify(reviews).save(fresh);
    }

    @Test
    void afterTheReminderTheReviewGivesOnePromptAndAnAttemptToWriteItIn() {
        ReviewItem afterReminder = review(ReviewStatus.PENDING, ReviewStage.PRACTICE, null, 0, true);
        afterReminder.startWithReminder();
        afterReminder.completeTheory();
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(afterReminder));
        when(sets.nextPrompt(user, point)).thenReturn(Optional.of(prompt()));
        when(sets.failedSentence(any(), any())).thenReturn(Optional.empty());
        when(reviews.assignedPackageIds(user)).thenReturn(List.of());
        PracticeAttempt attempt = attempt();
        when(sets.attemptFor(any(), any(), any())).thenReturn(attempt);
        var view = new PracticeAttemptView(attempt.id(), packageId, versionId, null, null, List.of());
        when(sets.viewOf(any(), any())).thenReturn(view);

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals("PRACTICE", result.stage());
        assertEquals(packageId, result.set().packageId());
        assertTrue(result.set().questions().isEmpty());
        assertEquals(view, result.writing().attempt());
        assertNull(result.writing().failedSentence());
        assertTrue(afterReminder.openSet().isPresent());
        verify(reviews).save(afterReminder);
    }

    @Test
    void aReviewWithNothingToRemindTheLearnerOfGoesStraightOnToThePrompt() {
        ReviewItem fresh = review(ReviewStatus.PENDING, ReviewStage.PRACTICE, null, 0, false);
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(fresh));
        when(sets.nextPrompt(user, point)).thenReturn(Optional.of(prompt()));
        when(sets.failedSentence(any(), any())).thenReturn(Optional.empty());
        when(reviews.assignedPackageIds(user)).thenReturn(List.of());
        PracticeAttempt attempt = attempt();
        when(sets.attemptFor(any(), any(), any())).thenReturn(attempt);
        when(sets.viewOf(any(), any())).thenReturn(new PracticeAttemptView(attempt.id(), packageId, versionId, null, null,
                List.of()));

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals("PRACTICE", result.stage());
        assertNotNull(result.writing().attempt());
        assertNull(result.maxFailedSets(), "an optional review has no failed-prompt limit to show");
    }

    @Test
    void anOpenPromptIsShownAgainWithItsAttemptAndNoNewSetIsAssigned() {
        ReviewSet open = new ReviewSet(UUID.randomUUID(), packageId, versionId);
        ReviewItem review = review(ReviewStatus.PENDING, ReviewStage.PRACTICE, open, 0, true);
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(review));
        PackageVersion version = new PackageVersion(versionId, packageId, "PRACTICE_SET", null, Map.of(), List.of());
        when(sets.versionOf(open)).thenReturn(Optional.of(version));
        PracticeAttempt attempt = attempt();
        when(sets.attemptFor(user, review, open)).thenReturn(attempt);
        when(sets.viewOf(attempt, version)).thenReturn(new PracticeAttemptView(attempt.id(), packageId, versionId, null,
                null, List.of()));

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals(open.id(), result.set().reviewSetId());
        assertNotNull(result.writing().attempt());
        verify(sets, never()).nextPrompt(any(), any());
        verify(reviews, never()).save(any());
    }

    @Test
    void whenNoUnseenPromptIsLeftABlockingReviewBecomesOptional() {
        ReviewItem review = review(ReviewStatus.PENDING, ReviewStage.PRACTICE, null, 1, true);
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(review));
        when(sets.nextPrompt(user, point)).thenReturn(Optional.empty());
        when(sets.failedSentence(any(), any())).thenReturn(Optional.empty());

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals("PENDING", result.reviewStatus());
        assertFalse(result.blocking());
        assertNull(result.writing());
        verify(reviews).save(review);
    }

    @Test
    void whenNoUnseenPromptIsLeftAnOptionalReviewIsSkipped() {
        ReviewItem review = review(ReviewStatus.PENDING, ReviewStage.PRACTICE, null, 1, false);
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(review));
        when(sets.nextPrompt(user, point)).thenReturn(Optional.empty());
        when(sets.failedSentence(any(), any())).thenReturn(Optional.empty());

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals("SKIPPED", result.reviewStatus());
        verify(reviews).save(review);
    }

    @Test
    void aFailedPromptShowsTheReminderAgainWithTheNewestFailedSentence() {
        ReviewItem review = review(ReviewStatus.PENDING, ReviewStage.THEORY, null, 1, true);
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(review));
        when(sets.failedSentence(any(), any())).thenReturn(Optional.of(failedSentence()));

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals("THEORY", result.stage());
        assertEquals(1, result.failedSets());
        assertEquals("I have a dog", result.writing().failedSentence().fix());
        verify(sets, never()).nextPrompt(any(), any());
        verify(reviews, never()).save(any());
    }

    @Test
    void aFinishedReviewIsShownAsItIsWithNoNewPrompt() {
        ReviewItem done = review(ReviewStatus.DONE, ReviewStage.PRACTICE, null, 0, true);
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(done));

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals("DONE", result.reviewStatus());
        assertNull(result.set());
        assertNull(result.writing());
        verify(sets, never()).nextPrompt(any(), any());
    }

    @Test
    void anotherLearnersReviewIsNotFound() {
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.empty());

        var error = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId));

        assertEquals(404, error.getStatus());
    }
}
