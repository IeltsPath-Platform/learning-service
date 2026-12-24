package com.ieltspath.learning.application.speaking.service;

import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LlmUsageQuota;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

/** How many Speaking submissions the AI grades for a learner in one day, whoever does the grading. */
@Component
public class SpeakingDailyAllowance {
    private static final Logger log = LoggerFactory.getLogger(SpeakingDailyAllowance.class);
    private static final String USAGE_KIND = "speaking_grading";

    private final LlmUsageQuota quota;
    private final AccessClient access;
    private final SpeakingPracticeSettings settings;
    private final Clock clock = Clock.systemUTC();

    public SpeakingDailyAllowance(LlmUsageQuota quota, AccessClient access, SpeakingPracticeSettings settings) {
        this.quota = quota;
        this.access = access;
        this.settings = settings;
    }

    /** Asks Access over HTTP, so it must not be called inside a transaction; the basic limit applies when it is down. */
    public int limitOf(UUID userId) {
        boolean premium;
        try {
            premium = access.premiumOf(userId);
        } catch (RuntimeException failure) {
            premium = false;
        }
        return premium ? settings.premiumDailyGradingLimit() : settings.dailyGradingLimit();
    }

    /** Takes one unit; returns its day, so the same unit can be given back, or empty when the day is used up. */
    public Optional<LocalDate> take(UUID userId, int limit) {
        LocalDate day = LocalDate.now(clock.withZone(ZoneId.of(settings.timezone())));
        return quota.tryConsume(userId, day, USAGE_KIND, limit) ? Optional.of(day) : Optional.empty();
    }

    public void giveBack(UUID userId, LocalDate day) {
        quota.release(userId, day, USAGE_KIND);
    }

    /** For a caller with nothing to undo: a unit that cannot be given back is only logged. */
    public void giveBackQuietly(UUID userId, LocalDate day) {
        try {
            giveBack(userId, day);
        } catch (RuntimeException exception) {
            log.warn("Speaking quota could not be given back: reason={}", exception.getClass().getSimpleName());
        }
    }
}
