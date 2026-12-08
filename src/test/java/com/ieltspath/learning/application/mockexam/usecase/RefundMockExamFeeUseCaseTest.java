package com.ieltspath.learning.application.mockexam.usecase;

import com.ieltspath.learning.domain.gamification.repository.RewardGrantRepository;
import com.ieltspath.learning.domain.mockexam.entity.MockExamStart;
import com.ieltspath.learning.domain.mockexam.repository.MockExamStartRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RefundMockExamFeeUseCaseTest {
    private final MockExamStartRepository starts = mock(MockExamStartRepository.class);
    private final RewardGrantRepository rewards = mock(RewardGrantRepository.class);
    private final RefundMockExamFeeUseCase useCase = new RefundMockExamFeeUseCase(starts, rewards);
    private final UUID attemptId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final UUID ledgerId = UUID.randomUUID();

    @Test
    void aPaidExamGetsItsFeeBackAsARefundOfTheDebit() {
        when(starts.findByAttemptId(attemptId)).thenReturn(Optional.of(start(12, ledgerId)));

        useCase.execute(attemptId);

        verify(rewards).enqueue(any(UUID.class), eq(userId), eq("AI_GRADING_REFUND"), eq(ledgerId.toString()), eq(12));
    }

    @Test
    void theSameResultAnnouncedTwiceNamesTheSameGrant() {
        when(starts.findByAttemptId(attemptId)).thenReturn(Optional.of(start(12, ledgerId)));
        var grant = org.mockito.ArgumentCaptor.forClass(UUID.class);

        useCase.execute(attemptId);
        useCase.execute(attemptId);

        verify(rewards, times(2)).enqueue(grant.capture(), any(), anyString(), anyString(), anyInt());
        org.junit.jupiter.api.Assertions.assertEquals(grant.getAllValues().get(0), grant.getAllValues().get(1));
    }

    @Test
    void aPremiumExamThatCostNothingRefundsNothing() {
        when(starts.findByAttemptId(attemptId)).thenReturn(Optional.of(start(0, null)));

        useCase.execute(attemptId);

        verify(rewards, never()).enqueue(any(UUID.class), any(), anyString(), anyString(), anyInt());
    }

    @Test
    void anAttemptLearningDidNotStartRefundsNothing() {
        when(starts.findByAttemptId(attemptId)).thenReturn(Optional.empty());

        useCase.execute(attemptId);

        verify(rewards, never()).enqueue(any(UUID.class), any(), anyString(), anyString(), anyInt());
    }

    private MockExamStart start(int cost, UUID ledger) {
        return new MockExamStart(UUID.randomUUID(), userId, UUID.randomUUID(), cost, requestId,
                MockExamStart.Status.STARTED, ledger, attemptId);
    }
}
