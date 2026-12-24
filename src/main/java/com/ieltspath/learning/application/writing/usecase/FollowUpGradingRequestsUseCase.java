package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.writing.port.WritingGradingRequestStore;
import com.ieltspath.learning.application.writing.port.WritingGradingRequestStore.Request;
import com.ieltspath.learning.application.writing.service.GradingServiceSettings;
import com.ieltspath.learning.application.writing.service.WritingGradingContractMapper;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Looks after the essays grading-service has not answered: asks again under the same request id, which never grades an
 * essay twice, and in the end fails the essay so its learner is not left waiting. Runs whatever the switch says, because
 * essays sent before it was turned off still wait for their answer.
 */
@Service
public class FollowUpGradingRequestsUseCase {
    private static final Logger log = LoggerFactory.getLogger(FollowUpGradingRequestsUseCase.class);

    private final WritingGradingRequestStore requests;
    private final WritingSubmissionRepository essays;
    private final WritingGradingContractMapper contract;
    private final ApplyWritingGradeUseCase apply;
    private final GradingServiceSettings settings;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public FollowUpGradingRequestsUseCase(WritingGradingRequestStore requests, WritingSubmissionRepository essays,
                                          WritingGradingContractMapper contract, ApplyWritingGradeUseCase apply,
                                          GradingServiceSettings settings,
                                          PlatformTransactionManager transactionManager) {
        this.requests = requests;
        this.essays = essays;
        this.contract = contract;
        this.apply = apply;
        this.settings = settings;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public void execute() {
        Instant now = clock.instant();
        for (UUID requestId : requests.findUnanswered(now.minus(settings.giveUpAfter()), settings.batchSize())) {
            var outcome = apply.execute(ApplyWritingGradeUseCase.Answer.failed(requestId, WritingSubmission.ABANDONED));
            log.warn("Essay grading given up without an answer: requestId={}, outcome={}", requestId, outcome);
        }
        Instant lastSentBefore = now.minus(settings.resendAfter());
        for (int sent = 0; sent < settings.batchSize(); sent++) {
            if (!Boolean.TRUE.equals(transaction.execute(status -> sendAgain(lastSentBefore)))) return;
        }
    }

    private boolean sendAgain(Instant lastSentBefore) {
        Request request = requests.lockUnanswered(lastSentBefore).orElse(null);
        if (request == null) return false;
        // The essay goes with its request, so it is always there; its text and prompt never change.
        WritingSubmission submission = essays.findOwned(request.submissionId(), request.userId()).orElseThrow();
        requests.sendAgain(contract.toRequest(request.id(), submission, request.sentAt()), clock.instant());
        log.warn("Essay grading asked for again: requestId={}, submissionId={}", request.id(), submission.id());
        return true;
    }
}