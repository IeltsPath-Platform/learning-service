package com.ieltspath.learning.application.speaking.service;

import com.ieltspath.learning.application.shared.service.GradingServiceSettingsFixture;
import com.ieltspath.learning.application.speaking.port.SpeechAnalysisClient;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpeakingAvailabilityTest {
    private final SpeechAnalysisClient speech = mock(SpeechAnalysisClient.class);
    private final SpeakingGrader grader = mock(SpeakingGrader.class);

    @Test
    void gradingHereNeedsBothServicesConfiguredHere() {
        when(speech.available()).thenReturn(true);
        assertFalse(available(true, false));

        when(grader.available()).thenReturn(true);
        assertTrue(available(true, false));
        assertFalse(available(false, false));
    }

    @Test
    void gradingServiceNeedsNothingConfiguredHereButTheFeatureItself() {
        assertTrue(available(true, true));
        assertFalse(available(false, true));
    }

    private boolean available(boolean enabled, boolean throughGradingService) {
        return new SpeakingAvailability(enabled ? SpeakingSettingsFixture.enabled() : SpeakingSettingsFixture.disabled(),
                GradingServiceSettingsFixture.speaking(throughGradingService), speech, grader).isAvailable();
    }
}
