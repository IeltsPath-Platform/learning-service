package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.writing.port.WritingGradingRequestStore;
import com.ieltspath.learning.application.writing.port.WritingGradingRequestStore.Request;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Records the answer of grading-service on the essay it was asked for, once per request. An answer to a request that is
 * already closed changes nothing, so a repeated delivery is harmless. A grade is stored as PAYMENT_PENDING; an essay that
 * costs nothing is then settled at once, one that costs points when its learner reads it.
 */
@Service
public class ApplyWritingGradeUseCase {
    public enum Outcome { GRADED, FAILED, ALREADY_APPLIED, NOT_AWAITED, UNKNOWN_REQUEST }

    /** {@code grade} is null when the essay was not graded; {@code failureCode} then says why. */
    public record Answer(UUID requestId, WritingGrade grade, String promptVersion, String failureCode) {
        public static Answer failed(UUID requestId, String failureCode) {
            return new Answer(requestId, null, null, failureCode);
        }
    }

    private record Applied(Outcome outcome, WritingSubmission submission) {}

    private static final Logger log = LoggerFactory.getLogger(ApplyWritingGradeUseCase.class);
    private static final String AI_UNAVAILABLE = "LLM_UNAVAILABLE";
    /** The failure codes the clients and the examiner fallback already know. */
    private static final Set<String> KNOWN_FAILURES = Set.of(AI_UNAVAILABLE, "AI_BUSY", "INVALID_GRADE",
            "INVALID_PROMPT", "RUBRIC_UNAVAILABLE", "PROMPT_VERSION_UNAVAILABLE", WritingSubmission.ABANDONED,
            EssaySubmissionFlow.DAILY_LIMIT_REACHED);

    private final WritingGradingRequestStore requests;
    private final WritingSubmissionRepository essays;
    private final EssaySubmissionFlow flow;
    private final SettleWritingSubmissionUseCase settlement;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public ApplyWritingGradeUseCase(WritingGradingRequestStore requests, WritingSubmissionRepository essays,
                                    EssaySubmissionFlow flow, SettleWritingSubmissionUseCase settlement,
                                    PlatformTransactionManager transactionManager) {
        this.requests = requests;
        this.essays = essays;
        this.flow = flow;
        this.settlement = settlement;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public Outcome execute(Answer answer) {
        Applied applied = transaction.execute(status -> apply(answer));
        WritingSubmission submission = applied.submission();
        if (submission != null && submission.status() == WritingSubmissionStatus.PAYMENT_PENDING
                && submission.pointCost() == 0) settle(submission);
        return applied.outcome();
    }

    private Applied apply(Answer answer) {
        Request request = requests.lock(answer.requestId()).orElse(null);
        if (request == null) return new Applied(Outcome.UNKNOWN_REQUEST, null);
        WritingSubmission submission = essays.findForUpdate(request.submissionId())
                .filter(essay -> request.id().equals(essay.gradingRequestId())).orElse(null);
        // Still settled below: the instance that stored the grade may have stopped before it settled it.
        if (request.finished()) return new Applied(Outcome.ALREADY_APPLIED, submission);

        Instant now = clock.instant();
        if (submission == null || submission.status() != WritingSubmissionStatus.GRADING) {
            flow.giveDailyUnitBack(request.userId(), request.quotaDay());
            requests.finish(request.id(), Outcome.NOT_AWAITED.name(), now);
            return new Applied(Outcome.NOT_AWAITED, null);
        }
        if (answer.grade() == null) {
            String code = failureCode(answer.failureCode());
            flow.storeFailure(submission, code);
            flow.giveDailyUnitBack(request.userId(), request.quotaDay());
            requests.finish(request.id(), code, now);
            return new Applied(Outcome.FAILED, submission);
        }
        if (!flow.storeGrade(submission, answer.grade(), answer.promptVersion())) {
            throw new IllegalStateException("A locked submission left GRADING: " + submission.id());
        }
        requests.finish(request.id(), Outcome.GRADED.name(), now);
        return new Applied(Outcome.GRADED, submission);
    }

    /** The essay stays PAYMENT_PENDING when this fails, and is settled when its learner reads it. */
    private void settle(WritingSubmission submission) {
        try {
            settlement.settle(submission);
        } catch (RuntimeException failure) {
            log.warn("Graded essay was not settled: submissionId={}, errorType={}", submission.id(),
                    failure.getClass().getSimpleName());
        }
    }

    /** A code of grading-service that Learning's clients do not know reads as the AI being unavailable. */
    static String failureCode(String code) {
        if ("LLM_BUSY".equals(code)) return "AI_BUSY";
        return code != null && KNOWN_FAILURES.contains(code) ? code : AI_UNAVAILABLE;
    }
}