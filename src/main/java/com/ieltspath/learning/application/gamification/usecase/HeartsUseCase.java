package com.ieltspath.learning.application.gamification.usecase;

import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.gamification.service.GamificationPurchases;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase.Kind;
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
    private final GamificationPurchases purchases;
    private final TransactionTemplate transaction;

    public HeartsUseCase(LearnerLock lock, HeartsService hearts, GamificationPurchases purchases,
                         PlatformTransactionManager transactionManager) {
        this.lock = lock;
        this.hearts = hearts;
        this.purchases = purchases;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public HeartsService.Snapshot view(UUID userId) {
        int planMax = hearts.planMax(userId);
        purchases.reconcile(userId, Kind.HEART_REFILL,
                purchase -> hearts.completeRefill(userId, purchase.maxHearts()), HeartsService.Snapshot.class);
        return transaction.execute(status -> {
            lock.lock(userId);
            return hearts.snapshot(userId, planMax);
        });
    }

    /**
     * Stores a priced refill before payment. Replays return the first result without filling consumed hearts again.
     */
    public HeartsService.Snapshot refill(UUID userId, UUID requestId) {
        int planMax = hearts.planMax(userId);
        return purchases.execute(userId, requestId, Kind.HEART_REFILL, () -> {
            hearts.requireRefillable(userId, planMax);
            return new GamificationPurchases.Quote(hearts.refillCost(), planMax);
        }, purchase -> hearts.completeRefill(userId, purchase.maxHearts()), HeartsService.Snapshot.class);
    }
}
