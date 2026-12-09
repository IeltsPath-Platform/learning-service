package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.result.ExaminerFallbackResult;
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
    private final WritingExaminerFallbackAvailability availability;
    private final HumanReviewUseCase reviews;
    private final HumanReviewClient client;
    private final LessonCompletion completion;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;
    public WritingExaminerFallbackUseCase(WritingSubmissionRepository essays, HumanReviewRequestRepository requests,
            ExaminerFallbackRepository sends, ExaminerFallbackQuota quota, WritingExaminerFallbackAvailability availability,
            HumanReviewUseCase reviews, HumanReviewClient client, LessonCompletion completion, LearnerLock lock,
            PlatformTransactionManager manager) {
        this.essays = essays; this.requests = requests; this.sends = sends; this.quota = quota;
        this.availability = availability; this.reviews = reviews; this.client = client;
        this.completion = completion; this.lock = lock; this.transaction = new TransactionTemplate(manager);
    }
    public ExaminerFallbackResult execute(UUID user, UUID id) {
        owned(user, id);
        int limit = quota.limit();
        WritingSubmission essay = transaction.execute(status -> {
            lock.lock(user);
            WritingSubmission found = essays.findForUpdate(id).filter(value -> value.userId().equals(user)).orElseThrow();
            if (availability.reviewEssay(found)) throw new LearningRequestException(409, "REVIEW_ESSAY_AI_ONLY",
                    "Bài viết của bài ôn tập chỉ do AI chấm, không gửi giám khảo được.");
            if (sends.find(id).isPresent()) return found;
            if (!found.canRequestExaminerFallback() || requests.findReviewId(id).isPresent()) throw ExaminerFallbackQuota.notAllowed();
            quota.reserve(user, id, "WRITING", found.pointCost(), limit);
            found.requestExaminerFallback();
            if (!essays.save(found)) throw ExaminerFallbackQuota.notAllowed();
            return found;
        });
        if (requests.findReviewId(id).isEmpty()) {
            UUID reviewId;
            try {
                var request = reviews.prepare(essay, null, true);
                reviewId = HumanReviewUseCase.createWithRetry(() -> client.createReview(request));
            } catch (LearningRequestException failure) {
                if (HumanReviewUseCase.refused(failure)) transaction.executeWithoutResult(status -> {
                    lock.lock(user);
                    if (requests.findReviewId(id).isPresent()) return;
                    sends.find(id).ifPresent(send -> {
                        WritingSubmission found = essays.findForUpdate(id).orElseThrow();
                        found.refuseExaminerFallback(send.originalPointCost());
                        if (!essays.save(found)) throw ExaminerFallbackQuota.notAllowed();
                        sends.delete(id);
                    });
                });
                throw ExaminerFallbackQuota.unavailable();
            }
            transaction.executeWithoutResult(status -> {
                lock.lock(user);
                requests.insert(id, user, reviewId);
            });
        }
        if (essay.blockId() != null) completion.readToRecord(user, essay.lessonId(), essay.blockId())
                .ifPresent(facts -> transaction.executeWithoutResult(status -> {
                    lock.lock(user);
                    completion.recordWriting(user, facts, essay.blockId());
                }));
        return new ExaminerFallbackResult(id, "AWAITING_EXAMINER", quota.remaining(user, limit));
    }
    private WritingSubmission owned(UUID user, UUID id) {
        return essays.findOwned(id, user).orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài nộp."));
    }
}
