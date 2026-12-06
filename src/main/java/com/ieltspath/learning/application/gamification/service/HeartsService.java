package com.ieltspath.learning.application.gamification.service;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.domain.gamification.aggregate.Hearts;
import com.ieltspath.learning.domain.gamification.exception.HeartsDepletedException;
import com.ieltspath.learning.domain.gamification.repository.HeartsRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Hearts of a learner. Callers hold the learner lock. The maximum follows the plan: PREMIUM has more hearts, and when
 * Access cannot say which plan a learner is on, the maximum already stored is kept.
 *
 * <p>Asking Access for the plan is an HTTP call, so it happens before the caller's transaction opens, never inside it:
 * {@link #planMax} reads the plan and the caller passes the result to {@link #requireHearts}, which opens the submission.
 * The steps after it ({@link #lose}, {@link #refillOnLevelUp}) work on the hearts and maximum that call stored.
 */
@Component
public class HeartsService {
    public record Snapshot(int hearts, int maxHearts, Instant nextHeartAt, int refillCost) {}

    private final HeartsRepository repository;
    private final AccessClient access;
    private final int standardMax;
    private final int premiumMax;
    private final int refillCost;
    private final Clock clock = Clock.systemUTC();

    public HeartsService(HeartsRepository repository, AccessClient access,
                         @Value("${learning.gamification.hearts.max:5}") int standardMax,
                         @Value("${learning.gamification.hearts.premium-max:7}") int premiumMax,
                         @Value("${learning.gamification.hearts.refill-cost:5}") int refillCost) {
        this.repository = repository;
        this.access = access;
        this.standardMax = standardMax;
        this.premiumMax = premiumMax;
        this.refillCost = refillCost;
    }

    /**
     * The maximum of the learner's plan: PREMIUM has more hearts, and when Access cannot say, the maximum already stored is
     * kept. Calls Access, so call it with no transaction open.
     */
    public int planMax(UUID userId) {
        try {
            return access.premium() ? premiumMax : standardMax;
        } catch (AccessUnavailableException unavailable) {
            return repository.find(userId).map(Hearts::max).orElse(standardMax);
        }
    }

    public Snapshot snapshot(UUID userId, int planMax) {
        return view(load(userId, planMax));
    }

    /** Refuses a heart-costing start or submission while the learner has no hearts. */
    public void requireHearts(UUID userId, int planMax) {
        Hearts hearts = load(userId, planMax);
        if (hearts.hearts() == 0) throw new HeartsDepletedException(hearts.nextHeartAt().orElse(null), refillCost);
    }

    /** Takes the hearts of the wrong objective answers of one new submission; the learner may end at zero. */
    public Snapshot lose(UUID userId, int wrongAnswers) {
        Hearts hearts = loadStored(userId);
        hearts.lose(wrongAnswers, clock.instant());
        repository.save(hearts);
        return view(hearts);
    }

    /** Refuses a refill when the hearts are already full. */
    public void requireRefillable(UUID userId, int planMax) {
        if (load(userId, planMax).full()) throw new LearningRequestException(409, "HEARTS_FULL",
                "Tim của bạn đang đầy, chưa cần nạp thêm.");
    }

    /**
     * Takes {@code refillCost} points for a full refill, under {@code requestId}, which Access treats as idempotent: a repeat
     * of the same request costs nothing more, so a failed save can be retried safely. Calls Access, so call it with no
     * transaction open.
     */
    public void chargeRefill(UUID userId, UUID requestId) {
        access.debit(userId, refillCost, "HEART_REFILL", requestId, requestId.toString(), "Hồi tim");
    }

    /** Fills the hearts once the refill has been paid. */
    public Snapshot completeRefill(UUID userId, int planMax) {
        Hearts hearts = load(userId, planMax);
        hearts.refillFull(clock.instant());
        repository.save(hearts);
        return view(hearts);
    }

    /** A level-up refills the hearts for free. */
    public void refillOnLevelUp(UUID userId) {
        Hearts hearts = loadStored(userId);
        hearts.refillFull(clock.instant());
        repository.save(hearts);
    }

    /** The learner's hearts now: the plan's maximum applied, the time regained, and saved. A new learner starts full. */
    private Hearts load(UUID userId, int max) {
        Instant now = clock.instant();
        Hearts hearts = repository.find(userId).orElseGet(() -> Hearts.start(userId, max, now));
        hearts.setMax(max, now);
        hearts.regen(now);
        repository.save(hearts);
        return hearts;
    }

    /**
     * The learner's hearts as last stored, with the time regained and no call to Access (the caller saves it): for the steps of a submission
     * that follow {@link #requireHearts}, which stored the plan's maximum. A learner with no hearts yet starts full at the
     * standard maximum, which the next {@link #requireHearts} corrects for a PREMIUM plan.
     */
    private Hearts loadStored(UUID userId) {
        Instant now = clock.instant();
        Hearts hearts = repository.find(userId).orElseGet(() -> Hearts.start(userId, standardMax, now));
        hearts.regen(now);
        return hearts;
    }

    private Snapshot view(Hearts hearts) {
        return new Snapshot(hearts.hearts(), hearts.max(), hearts.nextHeartAt().orElse(null), refillCost);
    }
}
