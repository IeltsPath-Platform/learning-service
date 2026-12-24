package com.ieltspath.learning.application.speaking.service;

import org.springframework.stereotype.Component;

/**
 * Whether a learner can be offered AI Speaking grading right now: the feature is switched on. grading-service has its own
 * configuration, which Learning does not know.
 */
@Component
public class SpeakingAvailability {
    private final SpeakingPracticeSettings settings;

    public SpeakingAvailability(SpeakingPracticeSettings settings) {
        this.settings = settings;
    }

    public boolean isAvailable() {
        return settings.enabled();
    }
}
