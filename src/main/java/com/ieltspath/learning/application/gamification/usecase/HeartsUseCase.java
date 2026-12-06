package com.ieltspath.learning.application.gamification.usecase;

import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * The learner's hearts: their state, and a refill bought with points. Access is asked for the plan and for the payment with
 * no transaction open; each database step is its own short transaction under the learner lock.
 */
@Service
public class HeartsUseCase {
    private final LearnerLock lock;
    private final HeartsService hearts;
    private final TransactionTemplate transaction;

    public HeartsUseCase(LearnerLock lock, HeartsService hearts, PlatformTransactionManager transactionManager) {
        this.lock = lock;
        this.hearts = hearts;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public HeartsService.Snapshot view(UUID userId) {
        int planMax = hearts.planMax(userId);
        return transaction.execute(status -> {
            lock.lock(userId);
            return hearts.snapshot(userId, planMax);
        });
    }

    /**
     * Checks that a refill is due, takes the points (idempotent by {@code requestId}), then fills the hearts. A failure after
     * the payment leaves the hearts as they were and the same request can be sent again at no further cost.
     */
    public HeartsService.Snapshot refill(UUID userId, UUID requestId) {
        int planMax = hearts.planMax(userId);
        transaction.executeWithoutResult(status -> {
            lock.lock(userId);
            hearts.requireRefillable(userId, planMax);
        });
        hearts.chargeRefill(userId, requestId);
        return transaction.execute(status -> {
            lock.lock(userId);
            return hearts.completeRefill(userId, planMax);
        });
    }
}
