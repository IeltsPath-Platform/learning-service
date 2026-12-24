package com.ieltspath.learning.application.speaking.service;

import com.ieltspath.learning.application.shared.service.GradingServiceSettings;
import com.ieltspath.learning.application.speaking.port.SpeechAnalysisClient;
import org.springframework.stereotype.Component;

/**
 * Whether a learner can be offered AI Speaking grading right now: the feature is switched on and, when Learning grades
 * itself, both services it depends on are configured. Offering it without them would let a learner record a whole test
 * that can never be graded. grading-service has its own configuration, which Learning does not know.
 */
@Component
public class SpeakingAvailability {
    private final SpeakingPracticeSettings settings;
    private final GradingServiceSettings gradingService;
    private final SpeechAnalysisClient speech;
    private final SpeakingGrader grader;

    public SpeakingAvailability(SpeakingPracticeSettings settings, GradingServiceSettings gradingService,
                                SpeechAnalysisClient speech, SpeakingGrader grader) {
        this.settings = settings;
        this.gradingService = gradingService;
        this.speech = speech;
        this.grader = grader;
    }

    public boolean isAvailable() {
        return settings.enabled() && (gradingService.speakingEnabled() || speech.available() && grader.available());
    }
}
