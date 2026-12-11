package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.result.ExaminerFallbackResult;
import com.ieltspath.learning.application.shared.service.ExaminerFallbackFee;
import com.ieltspath.learning.application.shared.service.ExaminerFallbackQuota;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.application.writing.service.WritingExaminerFallbackAvailability;
import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;

@Service
public class WritingExaminerFallbackUseCase {
    private final WritingSubmissionRepository essays;
    private final HumanReviewRequestRepository requests;
    private final ExaminerFallbackRepository sends;
    private final ExaminerFallbackQuota quota;
    private final ExaminerFallbackFee fee;
    private final WritingExaminerFallbackAvailability availability;
    private final HumanReviewUseCase reviews;
    private final HumanReviewClient client;
    private final LessonCompletion completion;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;
    public WritingExaminerFallbackUseCase(WritingSubmissionRepository essays, HumanReviewRequestRepository requests,
            ExaminerFallbackRepository sends, ExaminerFallbackQuota quota, ExaminerFallbackFee fee,
            WritingExaminerFallbackAvailability availability,
            HumanReviewUseCase reviews, HumanReviewClient client, LessonCompletion completion, LearnerLock lock,
            PlatformTransactionManager manager) {
        this.essays = essays; this.requests = requests; this.sends = sends; this.quota = quota; this.fee = fee;
        this.availability = availability; this.reviews = reviews; this.client = client;
        this.completion = completion; this.lock = lock; this.transaction = new TransactionTemplate(manager);
    }
    public ExaminerFallbackResult execute(UUID user, UUID id) {
        owned(user, id);
        int limit = quota.limit();
        Reserved reserved = transaction.execute(status -> {
            lock.lock(user);
            WritingSubmission found = essays.findForUpdate(id).filter(value -> value.userId().equals(user)).orElseThrow();
            if (availability.reviewEssay(found)) throw new LearningRequestException(409, "REVIEW_ESSAY_AI_ONLY",
                    "Bài viết của bài ôn tập chỉ do AI chấm, không gửi giáo viên được.");
            var existing = sends.find(id).filter(ExaminerFallbackRepository.Send::open);
            if (existing.isPresent()) return new Reserved(found, existing.get());
            if (!found.canRequestExaminerFallback() || requests.findReviewId(id).isPresent()) throw ExaminerFallbackQuota.notAllowed();
            var send = quota.reserve(user, id, "WRITING", found.pointCost(), limit);
            found.requestExaminerFallback();
            if (!essays.save(found)) throw ExaminerFallbackQuota.notAllowed();
            return new Reserved(found, send);
        });
        var essay = reserved.submission();
        var send = reserved.send();
        if (requests.findReviewId(id).isEmpty()) {
            int cost = send.originalPointCost();
            UUID ledger;
            try {
                ledger = fee.charge(user, id, send.generation(), cost);
            } catch (LearningRequestException failure) {
                if (ExaminerFallbackFee.notEnough(failure)) release(user, id, send.generation(), null, 0);
                throw failure;
            }
            boolean active = Boolean.TRUE.equals(transaction.execute(status -> {
                lock.lock(user);
                sends.recordLedger(id, send.generation(), ledger);
                var latest = sends.find(id).orElseThrow();
                if (latest.generation() == send.generation() && latest.open()) return true;
                fee.refund(user, id, send.generation(), ledger, cost);
                return false;
            }));
            if (!active) throw ExaminerFallbackQuota.notAllowed();
            UUID reviewId;
            try {
                var request = reviews.prepare(essay, null, true, send.generation());
                reviewId = HumanReviewUseCase.createWithRetry(() -> client.createReview(request));
            } catch (LearningRequestException failure) {
                if (HumanReviewUseCase.refused(failure)) release(user, id, send.generation(), ledger, cost);
                throw ExaminerFallbackQuota.unavailable();
            }
            transaction.executeWithoutResult(status -> {
                lock.lock(user);
                var latest = sends.find(id).orElseThrow();
                sends.recordReview(id, send.generation(), reviewId);
                if (latest.generation() == send.generation() && latest.open()) requests.insert(id, user, reviewId);
            });
        }
        if (essay.blockId() != null) completion.readToRecord(user, essay.lessonId(), essay.blockId())
                .ifPresent(facts -> transaction.executeWithoutResult(status -> {
                    lock.lock(user);
                    completion.recordWriting(user, facts, essay.blockId());
                }));
        return new ExaminerFallbackResult(id, "AWAITING_EXAMINER", quota.remaining(user, limit));
    }
    private record Reserved(WritingSubmission submission, ExaminerFallbackRepository.Send send) { }

    /** Assessment will not create the review: the submission goes back to FAILED, the place is freed and the fee returns. */
    private void release(UUID user, UUID id, int generation, UUID ledger, int cost) {
        transaction.executeWithoutResult(status -> {
            lock.lock(user);
            if (requests.findReviewId(id).isPresent()) return;
            sends.find(id).filter(send -> send.generation() == generation && send.open()).ifPresent(send -> {
                WritingSubmission found = essays.findForUpdate(id).orElseThrow();
                found.refuseExaminerFallback(send.originalPointCost());
                if (!essays.save(found)) throw ExaminerFallbackQuota.notAllowed();
                sends.release(id, generation);
                fee.refund(user, id, generation, ledger, cost);
            });
        });
    }
    private WritingSubmission owned(UUID user, UUID id) {
        return essays.findOwned(id, user).orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài nộp."));
    }
}
