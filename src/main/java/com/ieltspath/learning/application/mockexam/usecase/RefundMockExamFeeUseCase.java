package com.ieltspath.learning.application.mockexam.usecase;

import com.ieltspath.learning.application.shared.service.NameUuid;
import com.ieltspath.learning.domain.gamification.repository.RewardGrantRepository;
import com.ieltspath.learning.domain.mockexam.repository.MockExamStartRepository;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Gives back the fee of a mock exam whose result could not be completed because the AI did not grade the Writing or
 * Speaking the learner handed in. The refund is a grant of the fee's debit, the same kind a cancelled start gets, and
 * is queued in the caller's transaction. It is keyed by the debit, so a result announced twice refunds once.
 */
@Service
public class RefundMockExamFeeUseCase {
    private static final UUID REFUND_NAMESPACE =
            NameUuid.v5(NameUuid.DNS_NAMESPACE, "ielts-path:mock_exam_result_refund");

    private final MockExamStartRepository starts;
    private final RewardGrantRepository rewards;

    public RefundMockExamFeeUseCase(MockExamStartRepository starts, RewardGrantRepository rewards) {
        this.starts = starts;
        this.rewards = rewards;
    }

    /** Premium learners paid nothing, and an attempt Learning did not start has no fee: both are left alone. */
    public void execute(UUID attemptId) {
        starts.findByAttemptId(attemptId).ifPresent(start -> {
            if (start.ledgerEntryId() == null || start.pointCost() <= 0) return;
            rewards.enqueue(NameUuid.v5(REFUND_NAMESPACE, start.requestId().toString()), start.userId(),
                    StartMockExamUseCase.REFUND_REASON, start.ledgerEntryId().toString(), start.pointCost());
        });
    }
}
