package com.ieltspath.learning.application.shared.service;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.domain.gamification.repository.RewardGrantRepository;
import org.springframework.stereotype.Service;
import java.util.UUID;

/**
 * The points a learner pays when an AI grading that failed is sent to an examiner instead: the same amount the AI
 * grading would have cost (Premium learners paid nothing, so nothing is taken). Debit and refund keys include the
 * submission and send generation. Repeating an uncertain send reuses its debit; a refused, expired or cancelled
 * ungraded send returns that generation's fee.
 */
@Service
public class ExaminerFallbackFee {
    static final String REFERENCE_TYPE = "EXAMINER_FALLBACK";
    private static final String REFUND_REASON = "AI_GRADING_REFUND";
    private static final UUID REFUND_NAMESPACE = NameUuid.v5(NameUuid.DNS_NAMESPACE, "ielts-path:examiner_fallback_refund");

    private final AccessClient access;
    private final RewardGrantRepository rewards;

    public ExaminerFallbackFee(AccessClient access, RewardGrantRepository rewards) {
        this.access = access;
        this.rewards = rewards;
    }

    /**
     * Takes the fee and returns the ledger entry, or null when there is nothing to pay. Runs outside any transaction
     * and lock. Not enough points answers 402 and means nothing was taken; an unreachable Access answers 503 and the
     * debit may or may not have happened, which a repeat of the same call settles.
     */
    public UUID charge(UUID user, UUID submissionId, int cost) {
        return charge(user, submissionId, 1, cost);
    }

    public UUID charge(UUID user, UUID submissionId, int generation, int cost) {
        if (cost <= 0) return null;
        try {
            return access.debit(user, cost, REFERENCE_TYPE, submissionId, "examiner-fallback:" + key(submissionId, generation),
                    "Gửi bài cho giáo viên chấm");
        } catch (InsufficientPointsException insufficient) {
            throw notEnoughPoints();
        } catch (AccessUnavailableException unavailable) {
            throw new LearningRequestException(503, "PAYMENT_UNAVAILABLE",
                    "Dịch vụ thanh toán tạm thời không khả dụng. Bạn thử lại sau.");
        }
    }

    /** Queues the give-back inside the caller's transaction. Does nothing when no fee was taken. */
    public void refund(UUID user, UUID submissionId, UUID ledgerEntryId, int cost) {
        refund(user, submissionId, 1, ledgerEntryId, cost);
    }

    public void refund(UUID user, UUID submissionId, int generation, UUID ledgerEntryId, int cost) {
        if (ledgerEntryId == null || cost <= 0) return;
        rewards.enqueue(NameUuid.v5(REFUND_NAMESPACE, key(submissionId, generation)), user, REFUND_REASON,
                ledgerEntryId.toString(), cost);
    }

    private static String key(UUID id, int generation) {
        return id + (generation == 1 ? "" : ":" + generation);
    }

    public static boolean notEnough(LearningRequestException failure) {
        return "INSUFFICIENT_POINTS".equals(failure.getCode());
    }

    private static LearningRequestException notEnoughPoints() {
        return new LearningRequestException(402, "INSUFFICIENT_POINTS",
                "Bạn không đủ điểm để gửi bài cho giáo viên chấm.");
    }
}
