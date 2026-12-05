package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.review.port.ReviewTheoryCheckLog;
import com.ieltspath.learning.application.review.result.TheoryCheckResult;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SubmitTheoryCheckUseCaseTest {
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final LearnerLock lock = mock(LearnerLock.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final ReviewTheoryCheckLog checks = mock(ReviewTheoryCheckLog.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final List<String> events = new ArrayList<>();
    private boolean transactionOpen;

    private final UUID user = UUID.randomUUID();
    private final UUID reviewId = UUID.randomUUID();
    private final UUID lessonId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final SubmitExerciseCommand command = new SubmitExerciseCommand(requestId, List.of());
    private final SubmitTheoryCheckUseCase useCase = new SubmitTheoryCheckUseCase(content, lock, reviews, checks, manager);

    SubmitTheoryCheckUseCaseTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> {
            transactionOpen = true;
            events.add("open");
            return new SimpleTransactionStatus();
        });
        doAnswer(call -> {
            transactionOpen = false;
            events.add("commit");
            return null;
        }).when(manager).commit(any());
        doAnswer(call -> {
            transactionOpen = false;
            events.add("rollback");
            return null;
        }).when(manager).rollback(any());
        when(checks.find(requestId)).thenReturn(Optional.empty());
        when(reviews.findOwned(user, reviewId)).thenAnswer(call -> Optional.of(review(ReviewStage.THEORY)));
    }

    @Test
    void theLessonIsReadWithNoTransactionOpen() {
        when(content.getLesson(lessonId)).thenAnswer(call -> {
            events.add(transactionOpen ? "lesson read inside the transaction" : "lesson read outside");
            throw new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài học.");
        });

        TheoryCheckResult result = useCase.execute(user, reviewId, command);

        assertEquals("PRACTICE", result.stage());
        assertEquals(List.of("lesson read outside", "open", "commit"), events);
        verify(checks).save(any(), any(), any(), any(), any());
    }

    @Test
    void aReviewNotAtTheTheoryStageIsRefusedBeforeContentIsAsked() {
        when(reviews.findOwned(user, reviewId)).thenAnswer(call -> Optional.of(review(ReviewStage.PRACTICE)));

        var refused = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command));

        assertEquals("THEORY_NOT_REQUIRED", refused.getCode());
        verifyNoInteractions(content, lock);
        verify(manager, never()).getTransaction(any());
    }

    @Test
    void aRepeatedRequestIsReplayedWithoutAskingContent() {
        var stored = new TheoryCheckResult(reviewId, 0, 0, List.of(), "PRACTICE");
        when(checks.find(requestId)).thenReturn(Optional.of(new ReviewTheoryCheckLog.Stored(user, reviewId, stored)));

        assertSame(stored, useCase.execute(user, reviewId, command));

        verifyNoInteractions(content, lock);
        verify(manager, never()).getTransaction(any());
    }

    @Test
    void aFailingLessonReadFailsBeforeAnyTransactionOpens() {
        var unavailable = new LearningRequestException(503, "CONTENT_UNAVAILABLE", "Dịch vụ nội dung tạm thời không khả dụng.");
        when(content.getLesson(lessonId)).thenThrow(unavailable);

        var failed = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command));

        assertSame(unavailable, failed);
        verify(manager, never()).getTransaction(any());
        verifyNoInteractions(lock);
    }

    private ReviewItem review(ReviewStage stage) {
        return ReviewItem.restore(reviewId, user, UUID.randomUUID(), lessonId, ReviewStatus.PENDING, null, 1, null, stage,
                null, 0, "PRACTICE", true);
    }
}
