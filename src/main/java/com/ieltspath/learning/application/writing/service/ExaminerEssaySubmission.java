package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The steps every essay sent straight to an examiner shares, whether it answers a lesson block, a practice attempt or a
 * library prompt: the essay is stored AWAITING_EXAMINER (one transaction), then the credit is spent and the review is
 * created at Assessment with no transaction open ({@link HumanReviewUseCase#request}), then the caller's follow-up runs.
 * A resend of the same {@code requestId} continues the essay already stored, also to another examiner after a refusal.
 */
@Component
public class ExaminerEssaySubmission {
    private final WritingSubmissionRepository essays;
    private final HumanReviewUseCase reviews;
    private final TransactionTemplate transaction;

    public ExaminerEssaySubmission(WritingSubmissionRepository essays, HumanReviewUseCase reviews,
                                   PlatformTransactionManager transactionManager) {
        this.essays = essays;
        this.reviews = reviews;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * Reads and checks, with no transaction open, whatever storing a new essay needs, and returns the storing step that
     * runs inside the transaction. A refusal is thrown from here, before anything is stored or spent.
     */
    @FunctionalInterface
    public interface Intake {
        Supplier<WritingSubmission> prepare();
    }

    /**
     * Sends the essay of {@code requestId} to the examiner and returns the stored submission.
     *
     * @param sameEssay  whether a stored submission with this request id is the essay this request means (owner, target,
     *                   status); anything else is a {@code REQUEST_CONFLICT}
     * @param intake     for a request id not stored yet
     * @param afterReview runs once the review exists, with no transaction open; null for nothing
     */
    public WritingSubmission send(UUID userId, UUID requestId, UUID examinerId, Predicate<WritingSubmission> sameEssay,
                                  Intake intake, Consumer<WritingSubmission> afterReview) {
        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        WritingSubmission submission;
        if (existing.isPresent()) {
            submission = existing.get();
            if (!sameEssay.test(submission)) throw EssaySubmissionFlow.requestConflict();
        } else {
            Supplier<WritingSubmission> store = intake.prepare();
            submission = transaction.execute(status -> store.get());
            if (!sameEssay.test(submission)) throw EssaySubmissionFlow.requestConflict();
        }
        // No transaction is open: the credit is spent in Access and the review is made in Assessment.
        reviews.request(userId, submission.id(), examinerId);
        if (afterReview != null) afterReview.accept(submission);
        return submission;
    }
}
