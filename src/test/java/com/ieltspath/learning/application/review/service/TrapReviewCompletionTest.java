package com.ieltspath.learning.application.review.service;

import com.ieltspath.learning.application.shared.port.LearnerLock;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TrapReviewCompletionTest {
    private final ErrorTrapReviews reviews = mock(ErrorTrapReviews.class);
    private final LearnerLock lock = mock(LearnerLock.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final TrapReviewCompletion completion = new TrapReviewCompletion(reviews, lock, transactions);
    private final UUID user = UUID.randomUUID();
    private final UUID lesson = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();
    private final ErrorTrapReviews.DueTrap due = new ErrorTrapReviews.DueTrap(UUID.randomUUID(), "A", UUID.randomUUID());

    TrapReviewCompletionTest() {
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    @Test
    void nothingDueAsksNobodyAndOpensNoTransaction() {
        completion.run(user, lesson, List.of(), null);

        verifyNoInteractions(reviews, lock);
        verify(transactions, never()).getTransaction(any());
    }

    @Test
    void contentIsAskedFirstThenTheReviewsAreStoredUnderTheLock() {
        var planned = List.of(new ErrorTrapReviews.PlannedTrap(due.trapKnowledgePointId(), "A", due.parent(), lesson, true));
        when(reviews.resolve(user, lesson, List.of(due))).thenReturn(planned);

        completion.run(user, lesson, List.of(due), attempt);

        var order = inOrder(reviews, transactions, lock);
        order.verify(reviews).resolve(user, lesson, List.of(due));
        order.verify(transactions).getTransaction(any());
        order.verify(lock).lock(user);
        order.verify(reviews).createPlanned(user, planned, attempt);
    }

    @Test
    void nothingWithTrapSetsStoresNothing() {
        when(reviews.resolve(user, lesson, List.of(due))).thenReturn(
                List.of(new ErrorTrapReviews.PlannedTrap(due.trapKnowledgePointId(), "A", due.parent(), lesson, false)));

        completion.run(user, lesson, List.of(due), null);

        verify(transactions, never()).getTransaction(any());
        verify(reviews, never()).createPlanned(any(), any(), any());
    }

    @Test
    void aFailureIsLoggedAndNeverReachesTheCommittedSubmission() {
        when(reviews.resolve(eq(user), eq(lesson), any())).thenThrow(new IllegalStateException("content unavailable"));

        completion.run(user, lesson, List.of(due), null);

        verify(reviews, never()).createPlanned(any(), any(), any());
    }
}
