package com.ieltspath.learning.application.speaking.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpeakingAvailabilityTest {
    @Test
    void aiGradingIsOfferedWhileTheFeatureIsOn() {
        assertTrue(new SpeakingAvailability(SpeakingSettingsFixture.enabled()).isAvailable());
        assertFalse(new SpeakingAvailability(SpeakingSettingsFixture.disabled()).isAvailable());
    }
}
