package com.ieltspath.learning.application.gamification.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.gamification.service.GamificationPurchases;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.study.service.LearnerTimezones;
import com.ieltspath.learning.domain.gamification.repository.StreakRepository;
import com.ieltspath.learning.domain.gamification.service.StreakRules;
import com.ieltspath.learning.domain.gamification.vo.StreakState;
import com.ieltspath.learning.domain.gamification.vo.StreakView;
import com.ieltspath.learning.domain.gamification.vo.GamificationPurchase.Kind;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

/** The learner's streak: how it stands today, and a freeze bought with points. */
@Service
public class StreakUseCase {
    private final LearnerLock lock;
    private final StreakRepository streaks;
    private final GamificationPurchases purchases;
    private final LearnerTimezones timezones;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public StreakUseCase(LearnerLock lock, StreakRepository streaks, GamificationPurchases purchases, LearnerTimezones timezones,
                         PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.streaks = streaks;
        this.purchases = purchases;
        this.timezones = timezones;
    }

    /**
     * Applies the empty days up to yesterday and stores the result, so a lost streak is kept as lost. The learner's
     * time zone (which may come from the user service) is read before the transaction and the lock open.
     */
    public StreakView view(UUID userId) {
        LocalDate today = today(userId);
        purchases.reconcile(userId, Kind.STREAK_FREEZE, purchase -> completeFreeze(userId, today), StreakView.class);
        return transaction.execute(status -> {
            lock.lock(userId);
            StreakState stored = streaks.find(userId).orElse(StreakState.empty());
            StreakState decided = StreakRules.forRead(stored, today);
            if (!decided.equals(stored)) streaks.save(userId, decided);
            return StreakView.of(decided, today);
        });
    }

    /**
     * Freezes the price before payment and records the benefit with its original response. Replays never grant a new item.
     */
    public StreakView buyFreeze(UUID userId, UUID requestId) {
        LocalDate today = today(userId);
        return purchases.execute(userId, requestId, Kind.STREAK_FREEZE, () -> {
            StreakState state = StreakRules.forRead(streaks.find(userId).orElse(StreakState.empty()), today);
            if (state.freezeAvailable()) {
                throw new LearningRequestException(409, "FREEZE_ALREADY_OWNED", "Bạn đã có sẵn vật phẩm bảo vệ chuỗi ngày học.");
            }
            if (state.currentDays() == 0) {
                throw new LearningRequestException(409, "NO_STREAK_TO_PROTECT", "Bạn chưa có chuỗi ngày học nào để bảo vệ.");
            }
            if (StreakRules.overLimit(state, today)) {
                throw new LearningRequestException(409, "FREEZE_LIMIT", "Bạn đã dùng bảo vệ chuỗi đạt giới hạn liên tiếp cho phép.");
            }
            return new GamificationPurchases.Quote(StreakRules.freezeCost(state, today), 0);
        }, purchase -> completeFreeze(userId, today), StreakView.class);
    }

    private StreakView completeFreeze(UUID userId, LocalDate today) {
        StreakState state = StreakRules.forRead(streaks.find(userId).orElse(StreakState.empty()), today);
        StreakState bought = StreakRules.buyFreeze(state, today);
        streaks.save(userId, bought);
        return StreakView.of(bought, today);
    }

    private LocalDate today(UUID userId) {
        return LocalDate.now(clock.withZone(timezones.zoneOf(userId)));
    }
}
