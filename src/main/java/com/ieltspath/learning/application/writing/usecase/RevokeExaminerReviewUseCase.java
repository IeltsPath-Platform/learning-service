package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * An examiner review is gone: the learner cancelled it, or Assessment closed it because nobody graded it (its credit went
 * back). The request is marked closed, so the essay no longer finishes its lesson block. When no other essay keeps the
 * block done, the block is taken back and, if it had finished the lesson, so is the completion (and the topic's pass when
 * it came from the lessons); the learner writes again with the AI or sends the essay to an examiner again. Nothing is read
 * from Content. Idempotent: closing twice, or an essay that is not a lesson block's, changes nothing more.
 */
@Service
public class RevokeExaminerReviewUseCase {
    private final LearnerLock lock;
    private final WritingSubmissionRepository essays;
    private final HumanReviewRequestRepository requests;
    private final LessonCompletion completion;
    private final TransactionTemplate transaction;

    public RevokeExaminerReviewUseCase(LearnerLock lock, WritingSubmissionRepository essays,
                                       HumanReviewRequestRepository requests, LessonCompletion completion,
                                       PlatformTransactionManager transactionManager) {
        this.lock = lock;
        this.essays = essays;
        this.requests = requests;
        this.completion = completion;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** @param submissionId the learner's essay the review was asked for */
    public void execute(UUID userId, UUID submissionId) {
        transaction.executeWithoutResult(status -> revoke(userId, submissionId));
    }

    /** A later send must never be revoked by the previous send's closure. */
    public void executeFallback(UUID userId, UUID submissionId) {
        transaction.executeWithoutResult(status -> {
            lock.lock(userId);
            var essay = essays.findOwned(submissionId, userId).orElse(null);
            if (essay == null || essay.status() != com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus.FAILED
                    || requests.findReviewId(submissionId).isPresent() || essay.blockId() == null) return;
            completion.revokeWriting(userId, essay.lessonId(), essay.blockId());
        });
    }

    private void revoke(UUID userId, UUID submissionId) {
        lock.lock(userId);
        WritingSubmission essay = essays.findOwned(submissionId, userId).orElse(null);
        // Only the learner's own essay can be closed: a review of someone else's changes nothing here.
        if (essay == null) return;
        requests.close(submissionId);
        if (essay.blockId() == null) return;
        completion.revokeWriting(userId, essay.lessonId(), essay.blockId());
    }
}
