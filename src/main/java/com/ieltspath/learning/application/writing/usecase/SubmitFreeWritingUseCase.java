package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.service.EssayPrompts;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.FreeWritingPrompts;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Takes an essay written for a prompt of the practice library (free writing or the step-by-step guide) for grading,
 * with the same paid flow as a lesson essay: graded by {@code WritingGradingJob} outside any transaction, charged once,
 * resumable with the same {@code requestId}. The essay belongs to no lesson, so nothing else is recorded.
 */
@Service
public class SubmitFreeWritingUseCase {
    private final FreeWritingPrompts prompts;
    private final LearnerLock lock;
    private final WritingSubmissionRepository essays;
    private final EssaySubmissionFlow flow;
    private final TransactionTemplate transaction;
    private final WritingSubmissionViewAssembler view;
    private final Clock clock = Clock.systemUTC();

    public SubmitFreeWritingUseCase(FreeWritingPrompts prompts, LearnerLock lock,
                                    WritingSubmissionRepository essays, EssaySubmissionFlow flow,
                                    PlatformTransactionManager transactionManager,
                                    WritingSubmissionViewAssembler view) {
        this.prompts = prompts;
        this.lock = lock;
        this.essays = essays;
        this.flow = flow;
        this.transaction = new TransactionTemplate(transactionManager);
        this.view = view;
    }

    public WritingSubmissionResult execute(UUID userId, UUID packageVersionId, UUID questionVersionId, UUID requestId,
                                           String essayText) {
        int words = flow.validate(essayText);

        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        if (existing.isPresent()) {
            WritingSubmission submission = existing.get();
            requireSameRequest(submission, userId, questionVersionId, essayText);
            if (submission.status() == WritingSubmissionStatus.GRADED
                    || submission.status() == WritingSubmissionStatus.GRADING) return view.assemble(submission);
            if (submission.status() == WritingSubmissionStatus.PAYMENT_PENDING) return settle(submission);
        }
        FreeWritingPrompts.ResolvedPrompt prompt = prompts.resolve(packageVersionId, questionVersionId);
        boolean premium = premiumFor(prompt.requiredFeatureKey());
        boolean unavailable = flow.graderUnavailable();

        Item item = prompt.item();
        if (!unavailable) flow.requireBalance(premium);

        Started started = transaction.execute(status -> {
            Started saved = startGrading(userId, item, requestId, essayText,
                words, premium);
            if (unavailable && saved.started()) flow.preserveUnavailable(saved.submission(), true);
            return saved;
        });
        WritingSubmission grading = started.submission();
        if (unavailable && started.started()) throw EssaySubmissionFlow.gradingUnavailable(grading.id());
        if (grading.status() == WritingSubmissionStatus.PAYMENT_PENDING) return settle(grading);
        return view.assemble(grading);
    }

    private boolean premiumFor(String requiredFeatureKey) {
        if (requiredFeatureKey == null) return flow.premiumLearner();
        final boolean premium;
        try {
            premium = flow.premiumStatus();
        } catch (AccessUnavailableException exception) {
            throw entitlementUnavailable();
        }
        if (!premium) throw premiumRequired();
        return true;
    }

    private static com.ieltspath.learning.application.shared.exception.LearningRequestException premiumRequired() {
        return new com.ieltspath.learning.application.shared.exception.LearningRequestException(403, "PREMIUM_REQUIRED",
                "Đề này dành cho tài khoản Premium. Nâng cấp để luyện đề này.");
    }

    private static com.ieltspath.learning.application.shared.exception.LearningRequestException entitlementUnavailable() {
        return new com.ieltspath.learning.application.shared.exception.LearningRequestException(503,
                "ENTITLEMENT_UNAVAILABLE", "Chưa kiểm tra được gói Premium. Vui lòng thử lại sau.");
    }

    /** Debits a graded essay once and records it GRADED; nothing is debited when it costs nothing. */
    public WritingSubmissionResult settle(WritingSubmission submission) {
        return flow.charge(submission, "free-writing:" + submission.userId() + ":" + submission.requestId(),
                "Writing practice grading", (charged, ledgerEntryId) -> transaction.execute(
                        status -> finish(charged, ledgerEntryId)));
    }

    private record Started(WritingSubmission submission, boolean started) {}

    private Started startGrading(UUID userId, Item item, UUID requestId, String essayText, int words,
                                           boolean premium) {
        lock.lock(userId);
        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        if (existing.isPresent()) {
            WritingSubmission submission = existing.get();
            requireSameRequest(submission, userId, item.questionVersionId(), essayText);
            if (submission.status() == WritingSubmissionStatus.GRADED
                    || submission.status() == WritingSubmissionStatus.GRADING
                    || submission.status() == WritingSubmissionStatus.PAYMENT_PENDING) return new Started(submission, false);
            if (submission.status() != WritingSubmissionStatus.FAILED) throw EssaySubmissionFlow.gradingInProgress();
        }
        Instant now = clock.instant();
        boolean gradingInProgress = false;
        for (WritingSubmission grading : essays.findGradingFree(userId, item.questionVersionId())) {
            if (grading.isStale(now.minusSeconds(flow.staleGradingSeconds()))) {
                grading.abandon();
                if (!essays.save(grading)) gradingInProgress = true;
            } else {
                gradingInProgress = true;
            }
        }
        if (gradingInProgress) throw EssaySubmissionFlow.gradingInProgress();
        if (existing.isEmpty()) {
            // A graded essay still waiting for its debit may already have been charged: a second one would be paid again.
            essays.findPaymentPendingFree(userId, item.questionVersionId()).ifPresent(unpaid -> {
                throw EssaySubmissionFlow.paymentPending(unpaid.id());
            });
            WritingSubmission submission = WritingSubmission.startFree(UUID.randomUUID(), userId, requestId,
                    essayText, words, EssayPrompts.of(item), flow.pointCost(premium), now);
            essays.save(submission);
            return new Started(submission, true);
        }
        WritingSubmission submission = existing.get();
        if (submission.status() != WritingSubmissionStatus.FAILED) throw EssaySubmissionFlow.gradingInProgress();
        submission.restart(now, flow.pointCost(premium));
        if (!essays.save(submission)) throw EssaySubmissionFlow.gradingInProgress();
        return new Started(submission, true);
    }

    private static void requireSameRequest(WritingSubmission submission, UUID userId, UUID questionVersionId,
                                           String essayText) {
        if (!submission.userId().equals(userId) || !submission.isFree()
                || !questionVersionId.equals(submission.prompt().questionVersionId())
                || !submission.essayText().equals(essayText)) throw EssaySubmissionFlow.requestConflict();
    }

    private WritingSubmissionResult finish(WritingSubmission charged, UUID ledgerEntryId) {
        lock.lock(charged.userId());
        WritingSubmission submission = essays.findForUpdate(charged.id()).orElseThrow();
        if (submission.status() == WritingSubmissionStatus.GRADED) return view.assemble(submission);
        submission.markGraded(ledgerEntryId);
        essays.save(submission);
        return view.assemble(submission);
    }
}
