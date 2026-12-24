package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.writing.port.WritingGradingRequestStore;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.WritingGradingContractMapper;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Hands the essays learners have sent to grading-service. Each essay is one short transaction that takes a unit of the
 * learner's day, records the request and queues the event, so an essay is never counted without being sent, nor sent
 * twice. {@link ApplyWritingGradeUseCase} takes the answer.
 */
@Service
public class SendEssaysForGradingUseCase {
    private final WritingSubmissionRepository essays;
    private final WritingGradingRequestStore requests;
    private final EssaySubmissionFlow flow;
    private final WritingGradingContractMapper contract;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @Autowired
    public SendEssaysForGradingUseCase(WritingSubmissionRepository essays, WritingGradingRequestStore requests,
                                       EssaySubmissionFlow flow, WritingGradingContractMapper contract,
                                       PlatformTransactionManager transactionManager) {
        this.essays = essays;
        this.requests = requests;
        this.flow = flow;
        this.contract = contract;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = Clock.systemUTC();
    }

    /**
     * @param leaseBefore an essay Learning itself started to grade after this instant is left to that attempt
     * @return how many essays were taken, sent or refused because the learner's day is used up
     */
    public int execute(int limit, Instant leaseBefore) {
        int taken = 0;
        while (taken < limit && Boolean.TRUE.equals(transaction.execute(status -> sendNext(leaseBefore)))) taken++;
        return taken;
    }

    private boolean sendNext(Instant leaseBefore) {
        WritingSubmission submission = essays.lockUnsentGrading(leaseBefore).orElse(null);
        if (submission == null) return false;
        LocalDate day = flow.quotaDay();
        if (!flow.takeDailyUnit(submission, day)) {
            flow.storeFailure(submission, EssaySubmissionFlow.DAILY_LIMIT_REACHED);
            return true;
        }
        Instant now = clock.instant();
        requests.send(contract.toRequest(UUID.randomUUID(), submission, now), day, now);
        return true;
    }
}