package com.ieltspath.learning.domain.gamification.vo;

import java.util.UUID;

/** A paid benefit and its original result, retained after the benefit has been consumed. */
public record GamificationPurchase(UUID id, UUID requestId, UUID userId, Kind kind, int pointCost,
                                   int maxHearts, Status status, String resultJson, String failureCode) {
    public enum Kind { HEART_REFILL, STREAK_FREEZE }
    public enum Status { PENDING, COMPLETED, DECLINED }
}
