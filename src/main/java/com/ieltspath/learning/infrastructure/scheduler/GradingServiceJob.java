package com.ieltspath.learning.infrastructure.scheduler;

import com.ieltspath.learning.application.shared.service.GradingServiceSettings;
import com.ieltspath.learning.application.writing.usecase.FollowUpGradingRequestsUseCase;
import com.ieltspath.learning.application.writing.usecase.SendEssaysForGradingUseCase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends the essays learners wrote to grading-service. Several instances can run it together: each essay is locked while it is sent. */
@Component
public class GradingServiceJob {
    private final SendEssaysForGradingUseCase send;
    private final FollowUpGradingRequestsUseCase followUp;
    private final GradingServiceSettings settings;
    private final boolean enabled;

    public GradingServiceJob(SendEssaysForGradingUseCase send, FollowUpGradingRequestsUseCase followUp,
                             GradingServiceSettings settings,
                             @Value("${learning.writing.job.enabled:true}") boolean enabled) {
        this.send = send;
        this.followUp = followUp;
        this.settings = settings;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${learning.grading-service.poll-ms:1000}")
    public void send() {
        if (enabled) send.execute(settings.batchSize());
    }

    @Scheduled(fixedDelayString = "${learning.grading-service.follow-up-ms:30000}")
    public void followUp() {
        if (enabled) followUp.execute();
    }
}