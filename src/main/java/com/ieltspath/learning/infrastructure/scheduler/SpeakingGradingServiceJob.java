package com.ieltspath.learning.infrastructure.scheduler;

import com.ieltspath.learning.application.shared.service.GradingServiceSettings;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.speaking.usecase.FollowUpSpeakingGradingUseCase;
import com.ieltspath.learning.application.speaking.usecase.SendSpeakingForGradingUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends completed Speaking submissions to grading-service while {@code learning.grading-service.speaking-enabled} is on;
 * {@link SpeakingGradingJob} grades them here while it is off. Several instances can run it together: each submission is
 * locked while it is sent.
 */
@Component
@RequiredArgsConstructor
public class SpeakingGradingServiceJob {
    private final SendSpeakingForGradingUseCase send;
    private final FollowUpSpeakingGradingUseCase followUp;
    private final GradingServiceSettings gradingService;
    private final SpeakingPracticeSettings speaking;

    @Scheduled(fixedDelayString = "${learning.grading-service.poll-ms:1000}")
    public void send() {
        if (speaking.enabled() && gradingService.speakingEnabled()) send.execute(gradingService.batchSize());
    }

    @Scheduled(fixedDelayString = "${learning.grading-service.follow-up-ms:30000}")
    public void followUp() {
        followUp.execute();
    }
}
