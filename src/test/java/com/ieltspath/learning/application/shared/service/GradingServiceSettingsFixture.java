package com.ieltspath.learning.application.shared.service;

import java.time.Duration;

/** Settings for tests; production code gets them from {@code learning.grading-service.*}. */
public final class GradingServiceSettingsFixture {
    private GradingServiceSettingsFixture() {
    }

    public static GradingServiceSettings off() {
        return speaking(false);
    }

    /** Essays stay here; only Speaking follows the switch. */
    public static GradingServiceSettings speaking(boolean enabled) {
        return new GradingServiceSettings(false, enabled, 50, Duration.ofMinutes(5), Duration.ofMinutes(15),
                Duration.ofMinutes(30));
    }
}
