package com.ieltspath.learning.application.review.service;

import com.ieltspath.learning.application.shared.port.LearnerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collection;
import java.util.UUID;

/**
 * Creates the optional error-pattern reviews a submission made due, after the submission has committed: Content is asked
 * which of them have practice sets with no transaction or lock held, then the reviews are stored in a short transaction.
 * These reviews are a best-effort extra, so a failure here is logged and never undoes the submission.
 */
@Component
public class TrapReviewCompletion {
    private static final Logger log = LoggerFactory.getLogger(TrapReviewCompletion.class);

    private final ErrorTrapReviews reviews;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;

    public TrapReviewCompletion(ErrorTrapReviews reviews, LearnerLock lock, PlatformTransactionManager transactionManager) {
        this.reviews = reviews;
        this.lock = lock;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** {@code sourceAttemptId} is the Practice attempt the answers came from; null for any other source. */
    public void run(UUID userId, UUID submissionLessonId, Collection<ErrorTrapReviews.DueTrap> due, UUID sourceAttemptId) {
        if (due == null || due.isEmpty()) return;
        try {
            var planned = reviews.resolve(userId, submissionLessonId, due);
            if (planned.stream().noneMatch(ErrorTrapReviews.PlannedTrap::hasTrapSets)) return;
            transaction.executeWithoutResult(status -> {
                lock.lock(userId);
                reviews.createPlanned(userId, planned, sourceAttemptId);
            });
        } catch (RuntimeException failure) {
            log.warn("Skipping error-trap review creation: userId={}, reason={}", userId, failure.getMessage());
        }
    }
}
