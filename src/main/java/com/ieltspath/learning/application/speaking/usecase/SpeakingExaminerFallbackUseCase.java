package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.result.ExaminerFallbackResult;
import com.ieltspath.learning.application.shared.service.ExaminerFallbackQuota;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase;
import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class SpeakingExaminerFallbackUseCase {
    private final SpeakingSubmissionRepository submissions;
    private final SpeakingHumanReviewRequestRepository requests;
    private final ExaminerFallbackRepository sends;
    private final ExaminerFallbackQuota quota;
    private final HumanReviewClient client;
    private final GradingContent content;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;
    public SpeakingExaminerFallbackUseCase(SpeakingSubmissionRepository submissions, SpeakingHumanReviewRequestRepository requests,
            ExaminerFallbackRepository sends, ExaminerFallbackQuota quota, HumanReviewClient client, GradingContent content,
            LearnerLock lock, PlatformTransactionManager manager) {
        this.submissions = submissions; this.requests = requests; this.sends = sends; this.quota = quota;
        this.client = client; this.content = content; this.lock = lock; this.transaction = new TransactionTemplate(manager);
    }
    public ExaminerFallbackResult execute(UUID user, UUID id, boolean consent) {
        if (!consent) throw new LearningRequestException(422, "CONSENT_REQUIRED", "Bạn cần đồng ý để giáo viên nghe bản ghi giọng nói của mình.");
        submissions.findOwned(id, user).orElseThrow(() -> new LearningRequestException(404, "SPEAKING_SUBMISSION_NOT_FOUND", "Không tìm thấy bài nộp Speaking."));
        int limit = quota.limit();
        SpeakingSubmission submission = transaction.execute(status -> {
            lock.lock(user);
            SpeakingSubmission found = submissions.findForUpdate(id).filter(value -> value.userId().equals(user)).orElseThrow();
            if (sends.find(id).isPresent()) return found;
            if (!found.canRequestExaminerFallback() || requests.findReviewId(id).isPresent()) throw ExaminerFallbackQuota.notAllowed();
            quota.reserve(user, id, "SPEAKING", found.pointCost(), limit);
            found.requestExaminerFallback(Instant.now());
            submissions.save(found);
            return found;
        });
        if (requests.findReviewId(id).isEmpty()) {
            UUID reviewId;
            try {
                LearningContentClient.Rubric rubric;
                try { rubric = content.getActiveRubric("SPEAKING"); }
                catch (LearningRequestException failure) {
                    if (!"RUBRIC_UNAVAILABLE".equals(failure.getCode())) throw failure;
                    rubric = new LearningContentClient.Rubric("IELTS_SPEAKING", "SPEAKING", 1, null, List.of(), List.of());
                }
                var request = SpeakingExaminerReviewUseCase.prepare(submission, rubric, null, "LLM_FAILED");
                reviewId = HumanReviewUseCase.createWithRetry(() -> client.createSpeakingReview(request));
            } catch (LearningRequestException failure) {
                if (HumanReviewUseCase.refused(failure)) transaction.executeWithoutResult(status -> {
                    lock.lock(user);
                    if (requests.findReviewId(id).isPresent()) return;
                    sends.find(id).ifPresent(send -> {
                        SpeakingSubmission found = submissions.findForUpdate(id).orElseThrow();
                        found.refuseExaminerFallback(send.originalPointCost(), Instant.now());
                        submissions.save(found);
                        sends.delete(id);
                    });
                });
                throw ExaminerFallbackQuota.unavailable();
            }
            transaction.executeWithoutResult(status -> { lock.lock(user); requests.insert(id, user, reviewId); });
        }
        return new ExaminerFallbackResult(id, "AWAITING_EXAMINER", quota.remaining(user, limit));
    }
}
