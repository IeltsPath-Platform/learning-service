package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.service.GradingServiceSettings;
import com.ieltspath.learning.application.speaking.port.SpeakingGradingRequestStore;
import com.ieltspath.learning.application.speaking.port.SpeakingGradingRequestStore.Request;
import com.ieltspath.learning.application.speaking.service.SpeakingGradingContractMapper;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Looks after the Speaking submissions grading-service has not answered: asks again under the same request id, which never
 * grades one twice, and in the end closes the submission so its learner is not left waiting. Runs whatever the switch
 * says, because submissions sent before it was turned off still wait for their answer.
 */
@Service
public class FollowUpSpeakingGradingUseCase {
    /** Kept with the request; the learner sees the code of a grading that ran out of attempts. */
    static final String NO_ANSWER = "NO_ANSWER";
    private static final Logger log = LoggerFactory.getLogger(FollowUpSpeakingGradingUseCase.class);

    private final SpeakingGradingRequestStore requests;
    private final SpeakingSubmissionRepository submissions;
    private final SpeakingGradingContractMapper contract;
    private final ApplySpeakingGradeUseCase apply;
    private final GradingServiceSettings settings;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public FollowUpSpeakingGradingUseCase(SpeakingGradingRequestStore requests, SpeakingSubmissionRepository submissions,
                                          SpeakingGradingContractMapper contract, ApplySpeakingGradeUseCase apply,
                                          GradingServiceSettings settings,
                                          PlatformTransactionManager transactionManager) {
        this.requests = requests;
        this.submissions = submissions;
        this.contract = contract;
        this.apply = apply;
        this.settings = settings;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public void execute() {
        Instant now = clock.instant();
        for (UUID requestId : requests.findUnanswered(now.minus(settings.speakingGiveUpAfter()), settings.batchSize())) {
            var outcome = apply.execute(ApplySpeakingGradeUseCase.Answer.failed(requestId, NO_ANSWER));
            log.warn("Speaking grading given up without an answer: requestId={}, outcome={}", requestId, outcome);
        }
        Instant lastSentBefore = now.minus(settings.resendAfter());
        for (int sent = 0; sent < settings.batchSize(); sent++) {
            if (!Boolean.TRUE.equals(transaction.execute(status -> sendAgain(lastSentBefore)))) return;
        }
    }

    private boolean sendAgain(Instant lastSentBefore) {
        Request request = requests.lockUnanswered(lastSentBefore).orElse(null);
        if (request == null) return false;
        // The submission goes with its request, so it is always there; its recordings never change once it is complete.
        SpeakingSubmission submission = submissions.findById(request.submissionId()).orElseThrow();
        requests.sendAgain(contract.toRequest(request.id(), submission, request.sentAt()), clock.instant());
        log.warn("Speaking grading asked for again: requestId={}, submissionId={}", request.id(), submission.id());
        return true;
    }
}
