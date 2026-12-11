package com.ieltspath.learning.domain.gamification.repository;

import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase.Kind;
import java.util.Optional;
import java.util.UUID;

public interface GamificationPurchaseRepository {
    Optional<GamificationPurchase> findByRequestId(UUID requestId);
    Optional<GamificationPurchase> findPending(UUID userId, Kind kind);
    GamificationPurchase createPending(GamificationPurchase purchase);
    void beginPayment(UUID requestId);
    void complete(UUID requestId, UUID ledgerEntryId, String resultJson);
    /** A rejected attempt cannot close a purchase while another payment may still succeed. */
    void rejectPayment(UUID requestId, String failureCode);
}
