package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.speaking.port.SpeakingGradingRequestStore;
import com.ieltspath.learning.application.speaking.service.SpeakingDailyAllowance;
import com.ieltspath.learning.application.speaking.service.SpeakingGradingContractMapper;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository.Unsent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Hands completed Speaking submissions to grading-service. Each one is a short transaction that takes a unit of the
 * learner's day, records the request and queues the event, so a submission is never counted without being sent, nor sent
 * twice. {@link ApplySpeakingGradeUseCase} takes the answer.
 */
@Service
public class SendSpeakingForGradingUseCase {
    private static final Logger log = LoggerFactory.getLogger(SendSpeakingForGradingUseCase.class);
    private static final String DAILY_LIMIT_REACHED = "DAILY_LIMIT_REACHED";

    private final SpeakingSubmissionRepository submissions;
    private final SpeakingGradingRequestStore requests;
    private final SpeakingGradingContractMapper contract;
    private final SpeakingDailyAllowance allowance;
    private final SpeakingPracticeSettings settings;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public SendSpeakingForGradingUseCase(SpeakingSubmissionRepository submissions, SpeakingGradingRequestStore requests,
                                         SpeakingGradingContractMapper contract, SpeakingDailyAllowance allowance,
                                         SpeakingPracticeSettings settings,
                                         PlatformTransactionManager transactionManager) {
        this.submissions = submissions;
        this.requests = requests;
        this.contract = contract;
        this.allowance = allowance;
        this.settings = settings;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** Returns how many submissions were sent. One Learning itself is grading is left to that attempt until it is stale. */
    public int execute(int limit) {
        Instant now = clock.instant();
        Instant staleBefore = now.minusSeconds(settings.staleAfterSeconds());
        Instant retryBefore = now.minusSeconds(settings.retryDelaySeconds());
        int sent = 0;
        for (Unsent next : submissions.findUnsent(staleBefore, retryBefore, limit)) {
            int dailyLimit = allowance.limitOf(next.userId());
            if (Boolean.TRUE.equals(transaction.execute(status -> submissions.lockUnsent(next.id(), staleBefore, retryBefore)
                    .map(submission -> send(submission, dailyLimit)).orElse(false)))) sent++;
        }
        return sent;
    }

    private boolean send(SpeakingSubmission submission, int dailyLimit) {
        Instant now = clock.instant();
        if (submission.result() != null) {
            // Already graded (the run stopped before the status was saved): keep the grade, never grade twice.
            submission.paymentPending(submission.result(), submission.overallBand(), now);
            submissions.save(submission);
            return false;
        }
        LocalDate day = allowance.take(submission.userId(), dailyLimit).orElse(null);
        if (day == null) {
            // Not a failure of the grading: the submission waits and is looked at again after the retry delay.
            submission.retryable(DAILY_LIMIT_REACHED, now);
            submissions.save(submission);
            log.warn("Speaking grading deferred: submissionId={}, code={}", submission.id(), DAILY_LIMIT_REACHED);
            return false;
        }
        submission.sentForGrading(now);
        submissions.save(submission);
        requests.send(contract.toRequest(UUID.randomUUID(), submission, now), day, now);
        return true;
    }
}
