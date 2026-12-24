package com.ieltspath.learning.infrastructure.scheduler;

import com.ieltspath.learning.application.writing.service.GradingServiceSettings;
import com.ieltspath.learning.application.writing.usecase.FollowUpGradingRequestsUseCase;
import com.ieltspath.learning.application.writing.usecase.SendEssaysForGradingUseCase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Sends the essays learners wrote to grading-service while {@code learning.grading-service.writing-enabled} is on;
 * {@link WritingGradingJob} grades them here while it is off. Several instances can run it together: each essay is locked
 * while it is sent.
 */
@Component
public class GradingServiceJob {
    private final SendEssaysForGradingUseCase send;
    private final FollowUpGradingRequestsUseCase followUp;
    private final GradingServiceSettings settings;
    private final boolean enabled;
    private final int leaseSeconds;

    public GradingServiceJob(SendEssaysForGradingUseCase send, FollowUpGradingRequestsUseCase followUp,
                             GradingServiceSettings settings,
                             @Value("${learning.writing.job.enabled:true}") boolean enabled,
                             @Value("${learning.writing.job.lease-seconds:120}") int leaseSeconds) {
        this.send = send;
        this.followUp = followUp;
        this.settings = settings;
        this.enabled = enabled;
        this.leaseSeconds = leaseSeconds;
    }

    @Scheduled(fixedDelayString = "${learning.grading-service.poll-ms:1000}")
    public void send() {
        if (enabled && settings.writingEnabled()) {
            send.execute(settings.batchSize(), Instant.now().minusSeconds(leaseSeconds));
        }
    }

    @Scheduled(fixedDelayString = "${learning.grading-service.follow-up-ms:30000}")
    public void followUp() {
        if (enabled) followUp.execute();
    }
}