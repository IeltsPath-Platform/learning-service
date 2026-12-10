package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.service.ExaminerFallbackFee;
import com.ieltspath.learning.application.shared.service.ExaminerFallbackIdentity;
import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.Send;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingExaminerOutcomeRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Refund and restore only the current ungraded fallback send; all writes share the learner lock. */
@Service
public class CloseExaminerFallbackUseCase {
    private static final Logger log = LoggerFactory.getLogger(CloseExaminerFallbackUseCase.class);
    private final ExaminerFallbackRepository sends;
    private final WritingSubmissionRepository essays;
    private final SpeakingSubmissionRepository speaking;
    private final HumanReviewRequestRepository writingRequests;
    private final SpeakingHumanReviewRequestRepository speakingRequests;
    private final HumanReviewOutcomeRepository writingOutcomes;
    private final SpeakingExaminerOutcomeRepository speakingOutcomes;
    private final ExaminerFallbackFee fee;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;
    private final RevokeExaminerReviewUseCase revocation;

    public CloseExaminerFallbackUseCase(ExaminerFallbackRepository sends, WritingSubmissionRepository essays,
            SpeakingSubmissionRepository speaking, HumanReviewRequestRepository writingRequests,
            SpeakingHumanReviewRequestRepository speakingRequests, HumanReviewOutcomeRepository writingOutcomes,
            SpeakingExaminerOutcomeRepository speakingOutcomes, ExaminerFallbackFee fee, LearnerLock lock,
            PlatformTransactionManager manager, RevokeExaminerReviewUseCase revocation) {
        this.sends=sends; this.essays=essays; this.speaking=speaking; this.writingRequests=writingRequests;
        this.speakingRequests=speakingRequests; this.writingOutcomes=writingOutcomes; this.speakingOutcomes=speakingOutcomes;
        this.fee=fee; this.lock=lock; this.transaction=new TransactionTemplate(manager); this.revocation=revocation;
    }

    public Optional<Send> findReview(UUID user, UUID review, String skill) {
        return sends.findByReview(user, review).filter(send -> skill.equals(send.skill()));
    }

    /** False means this is not a fallback submission; the caller must keep the chosen-examiner path. */
    public boolean expire(UUID user, UUID submission, UUID job, String skill) {
        return execute(user, submission, job, skill, true);
    }

    public void cancel(UUID user, Send send, UUID review) {
        execute(user, send.submissionId(), review, send.skill(), false);
    }

    private boolean execute(UUID user, UUID submission, UUID identity, String skill, boolean expiry) {
        boolean handled = Boolean.TRUE.equals(transaction.execute(tx -> close(user, submission, identity, skill, expiry)));
        if (handled && "WRITING".equals(skill)) revocation.executeFallback(user, submission);
        return handled;
    }

    private boolean close(UUID user, UUID id, UUID identity, String skill, boolean expiry) {
        lock.lock(user);
        Send send = sends.find(id).filter(value -> value.userId().equals(user) && skill.equals(value.skill())).orElse(null);
        if (send == null) return false;
        if (!send.open() || send.completedAt() != null) return true;
        UUID mapped = "WRITING".equals(skill) ? writingRequests.findReviewId(id).orElse(null)
                : speakingRequests.findReviewId(id).orElse(null);
        UUID expected = send.reviewSubmissionId() != null ? send.reviewSubmissionId()
                : mapped != null ? mapped : ExaminerFallbackIdentity.requestId(id, send.generation());
        // Older Assessment used unrelated job ids. Only the first accepted send can have that legacy identity.
        // Rejected generations may precede it during a rolling upgrade, but cannot have emitted expiry events.
        boolean legacyFirst = expiry && mapped != null
                && !mapped.equals(ExaminerFallbackIdentity.requestId(id, send.generation()))
                && !sends.hasEarlierAcceptedSend(id, send.generation());
        if (identity == null || (!identity.equals(expected) && !legacyFirst)) return true;
        if (mapped != null && !mapped.equals(expected)) return true;

        Instant now = Instant.now();
        if ("WRITING".equals(skill)) {
            var essay = essays.findForUpdate(id).filter(value -> value.userId().equals(user)).orElse(null);
            if (essay == null || essay.status() != WritingSubmissionStatus.AWAITING_EXAMINER
                    || writingOutcomes.resultOf(id).isPresent()) return true;
            essay.refuseExaminerFallback(send.originalPointCost());
            if (!essays.save(essay)) throw new IllegalStateException("Bài viết đã thay đổi trong lúc đóng yêu cầu.");
            writingRequests.delete(id, expected);
        } else if ("SPEAKING".equals(skill)) {
            var answer = speaking.findForUpdate(id).filter(value -> value.userId().equals(user)).orElse(null);
            if (answer == null || answer.status() != SpeakingSubmissionStatus.AWAITING_EXAMINER
                    || speakingOutcomes.find(id).isPresent()) return true;
            answer.refuseExaminerFallback(send.originalPointCost(), now);
            speaking.save(answer);
            speakingRequests.delete(id, expected);
        } else return true;
        sends.recordReview(id, send.generation(), expected);
        if (send.ledgerEntryId() == null && send.originalPointCost() > 0) {
            log.warn("Fallback refund has no ledger: submissionId={}, generation={}", id, send.generation());
        }
        fee.refund(user, id, send.generation(), send.ledgerEntryId(), send.originalPointCost());
        sends.close(id, send.generation(), now);
        return true;
    }
}
