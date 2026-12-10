package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.result.ExaminerFallbackResult;
import com.ieltspath.learning.application.shared.service.ExaminerFallbackFee;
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
    private final ExaminerFallbackFee fee;
    private final HumanReviewClient client;
    private final GradingContent content;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;
    public SpeakingExaminerFallbackUseCase(SpeakingSubmissionRepository submissions, SpeakingHumanReviewRequestRepository requests,
            ExaminerFallbackRepository sends, ExaminerFallbackQuota quota, ExaminerFallbackFee fee, HumanReviewClient client,
            GradingContent content, LearnerLock lock, PlatformTransactionManager manager) {
        this.submissions = submissions; this.requests = requests; this.sends = sends; this.quota = quota; this.fee = fee;
        this.client = client; this.content = content; this.lock = lock; this.transaction = new TransactionTemplate(manager);
    }
    public ExaminerFallbackResult execute(UUID user, UUID id, boolean consent) {
        if (!consent) throw new LearningRequestException(422, "CONSENT_REQUIRED", "Bạn cần đồng ý để giáo viên nghe bản ghi giọng nói của mình.");
        submissions.findOwned(id, user).orElseThrow(() -> new LearningRequestException(404, "SPEAKING_SUBMISSION_NOT_FOUND", "Không tìm thấy bài nộp Speaking."));
        int limit = quota.limit();
        Reserved reserved = transaction.execute(status -> {
            lock.lock(user);
            SpeakingSubmission found = submissions.findForUpdate(id).filter(value -> value.userId().equals(user)).orElseThrow();
            var existing = sends.find(id).filter(ExaminerFallbackRepository.Send::open);
            if (existing.isPresent()) return new Reserved(found, existing.get());
            if (!found.canRequestExaminerFallback() || requests.findReviewId(id).isPresent()) throw ExaminerFallbackQuota.notAllowed();
            var send = quota.reserve(user, id, "SPEAKING", found.pointCost(), limit);
            found.requestExaminerFallback(Instant.now());
            submissions.save(found);
            return new Reserved(found, send);
        });
        var submission = reserved.submission();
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
                LearningContentClient.Rubric rubric;
                try { rubric = content.getActiveRubric("SPEAKING"); }
                catch (LearningRequestException failure) {
                    if (!"RUBRIC_UNAVAILABLE".equals(failure.getCode())) throw failure;
                    rubric = new LearningContentClient.Rubric("IELTS_SPEAKING", "SPEAKING", 1, null, List.of(), List.of());
                }
                var request = SpeakingExaminerReviewUseCase.prepare(submission, rubric, null, "LLM_FAILED", send.generation());
                reviewId = HumanReviewUseCase.createWithRetry(() -> client.createSpeakingReview(request));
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
        return new ExaminerFallbackResult(id, "AWAITING_EXAMINER", quota.remaining(user, limit));
    }
    private record Reserved(SpeakingSubmission submission, ExaminerFallbackRepository.Send send) { }

    /** Assessment will not create the review: the submission goes back to NEEDS_EXAMINER, the place is freed and the fee returns. */
    private void release(UUID user, UUID id, int generation, UUID ledger, int cost) {
        transaction.executeWithoutResult(status -> {
            lock.lock(user);
            if (requests.findReviewId(id).isPresent()) return;
            sends.find(id).filter(send -> send.generation() == generation && send.open()).ifPresent(send -> {
                SpeakingSubmission found = submissions.findForUpdate(id).orElseThrow();
                found.refuseExaminerFallback(send.originalPointCost(), Instant.now());
                submissions.save(found);
                sends.release(id, generation);
                fee.refund(user, id, generation, ledger, cost);
            });
        });
    }
}
