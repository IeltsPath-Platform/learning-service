package com.ieltspath.learning.application.review.service;

import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import com.ieltspath.learning.application.writing.service.WritingCriterionReviews;

/**
 * Creates the optional Writing and Speaking criterion reviews a practice submission made due, after the submission has
 * committed: Content is asked which points still have unseen sets with no transaction or lock held, then the reviews are
 * stored in a short transaction. A failure is logged and never undoes the submission.
 */
@Component
public class CriterionReviewCompletion {
    private static final Logger log = LoggerFactory.getLogger(CriterionReviewCompletion.class);

    private final WritingCriterionReviews reviews;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;

    public CriterionReviewCompletion(WritingCriterionReviews reviews, LearnerLock lock,
                                     PlatformTransactionManager transactionManager) {
        this.reviews = reviews;
        this.lock = lock;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public void run(UUID userId, UUID lessonId, Collection<FailedWritingCriterion> writing,
                    Collection<FailedWritingCriterion> speaking) {
        if (lessonId == null || (writing.isEmpty() && speaking.isEmpty())) return;
        try {
            Map<UUID, Integer> writingAvailable = reviews.writingAvailabilityOf(userId, writing);
            Map<UUID, Integer> speakingAvailable = reviews.availabilityOf(userId, speaking);
            transaction.executeWithoutResult(status -> {
                lock.lock(userId);
                if (!writing.isEmpty()) {
                    reviews.promoteRepeated(userId, writing);
                    reviews.createWithAvailability(userId, lessonId, writing, reviews.writingLimit(), writingAvailable);
                }
                if (!speaking.isEmpty()) {
                    reviews.createSpeakingWithAvailability(userId, lessonId, speaking, speakingAvailable);
                }
            });
        } catch (RuntimeException failure) {
            log.warn("Skipping criterion review creation: userId={}, reason={}", userId, failure.getMessage());
        }
    }
}
