package com.ieltspath.learning.infrastructure.scheduler;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.GradingServiceSettings;
import com.ieltspath.learning.application.writing.usecase.SettleWritingSubmissionUseCase;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Grades the lesson, practice and free-writing essays learners have sent, so no learner waits on an open request for
 * the model. A claim holds a row for {@code lease-seconds}: a job that dies leaves it to the next claim, and an essay
 * claimed {@code max-attempts} times without an answer is given up as FAILED, which the learner can send again. The LLM
 * runs outside every transaction; claims skip rows other instances hold. While essays go to grading-service
 * ({@code learning.grading-service.writing-enabled}), {@link GradingServiceJob} takes them instead.
 */
@Component
@EnableScheduling
public class WritingGradingJob {
    private static final Logger log = LoggerFactory.getLogger(WritingGradingJob.class);
    static final String GIVEN_UP = "GRADING_ABANDONED";

    private final WritingSubmissionRepository essays;
    private final EssaySubmissionFlow flow;
    private final SettleWritingSubmissionUseCase settlement;
    private final boolean enabled;
    private final int batchSize;
    private final int leaseSeconds;
    private final int maxAttempts;

    public WritingGradingJob(WritingSubmissionRepository essays, EssaySubmissionFlow flow,
                             SettleWritingSubmissionUseCase settlement, GradingServiceSettings gradingService,
                             @Value("${learning.writing.job.enabled:true}") boolean enabled,
                             @Value("${learning.writing.job.batch-size:3}") int batchSize,
                             @Value("${learning.writing.job.lease-seconds:120}") int leaseSeconds,
                             @Value("${learning.writing.job.max-attempts:2}") int maxAttempts) {
        this.essays = essays;
        this.flow = flow;
        this.settlement = settlement;
        this.enabled = enabled && !gradingService.writingEnabled();
        this.batchSize = batchSize;
        this.leaseSeconds = leaseSeconds;
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(fixedDelayString = "${learning.writing.job.poll-ms:2000}")
    public void poll() {
        if (enabled) gradeDue();
    }

    /** Grades what is due now; returns how many essays were claimed. */
    public int gradeDue() {
        Instant now = Instant.now();
        Instant leaseBefore = now.minusSeconds(leaseSeconds);
        int abandoned = essays.failUnfinishedGrading(leaseBefore, maxAttempts, GIVEN_UP);
        if (abandoned > 0) log.warn("Essay grading given up after {} claims: count={}", maxAttempts, abandoned);
        List<WritingSubmission> claimed = essays.claimGrading(batchSize, now, leaseBefore, maxAttempts);
        claimed.forEach(this::grade);
        return claimed.size();
    }

    private void grade(WritingSubmission submission) {
        // The point cost was fixed when the essay was sent: nothing is owed by a Premium learner.
        boolean free = submission.pointCost() == 0;
        try {
            flow.grade(submission, free);
            if (free) settlement.settle(submission);
        } catch (LearningRequestException outcome) {
            // The flow has already recorded the outcome on the submission (FAILED, or a debit failure); the learner reads it.
            log.info("Essay grading ended without a grade: submissionId={}, code={}", submission.id(), outcome.getCode());
        } catch (RuntimeException failure) {
            // Left GRADING: the claim expires and the essay is tried again, then given up after the last attempt.
            log.warn("Essay grading failed: submissionId={}, errorType={}", submission.id(), failure.getClass().getSimpleName());
        }
    }
}
