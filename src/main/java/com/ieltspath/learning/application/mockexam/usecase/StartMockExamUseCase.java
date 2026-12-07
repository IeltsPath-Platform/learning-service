package com.ieltspath.learning.application.mockexam.usecase;

import com.ieltspath.learning.application.mockexam.exception.MockStartRefusedException;
import com.ieltspath.learning.application.mockexam.port.MockExamClient;
import com.ieltspath.learning.application.mockexam.result.MockExamStartResult;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.service.NameUuid;
import com.ieltspath.learning.domain.gamification.repository.RewardGrantRepository;
import com.ieltspath.learning.domain.mockexam.entity.MockExamStart;
import com.ieltspath.learning.domain.mockexam.repository.MockExamStartRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

/**
 * Starts a mock exam. A Free learner pays {@code learning.mock-exam.free-point-cost} points first, a Premium learner
 * nothing. Access and Assessment are never called while a transaction or the learner lock is held: the request is first
 * written as {@code PENDING} under the lock and committed; the fee is then taken (idempotent by the request id); only
 * then is Assessment asked to open the exam, which is also idempotent by the request id. Whatever fails after the intent
 * leaves it {@code PENDING}, and a repeat of the same request, or of any other mock start by the learner, settles it.
 *
 * <p>What Assessment can refuse is asked before the fee is taken, so a learner who reached the limit or lacks Premium is
 * never charged. A refusal that still comes after the fee, because the learner started elsewhere in between, gives the
 * fee back: a refund grant of the debit goes to Access the way an accepted AI result report does.
 */
@Service
public class StartMockExamUseCase {
    /** Access refunds a debit that is not a heart refill, course unlock or streak freeze under this reason. */
    static final String REFUND_REASON = "AI_GRADING_REFUND";
    static final String DEBIT_REFERENCE_TYPE = "MOCK_EXAM";
    private static final UUID REFUND_NAMESPACE =
            NameUuid.v5(NameUuid.DNS_NAMESPACE, "ielts-path:mock_exam_start_refund");

    private final LearnerLock lock;
    private final MockExamStartRepository starts;
    private final AccessClient access;
    private final MockExamClient assessment;
    private final RewardGrantRepository rewards;
    private final TransactionTemplate transaction;
    private final int freePointCost;

    public StartMockExamUseCase(LearnerLock lock, MockExamStartRepository starts, AccessClient access,
                                MockExamClient assessment, RewardGrantRepository rewards,
                                PlatformTransactionManager transactionManager,
                                @Value("${learning.mock-exam.free-point-cost:12}") int freePointCost) {
        this.lock = lock;
        this.starts = starts;
        this.access = access;
        this.assessment = assessment;
        this.rewards = rewards;
        this.transaction = new TransactionTemplate(transactionManager);
        this.freePointCost = freePointCost;
    }

    public MockExamStartResult execute(UUID userId, UUID packageVersionId, UUID requestId) {
        if (requestId == null) {
            throw new LearningRequestException(400, "IDEMPOTENCY_KEY_REQUIRED", "Thiếu mã định danh yêu cầu.");
        }
        settleOthers(userId, requestId);

        Optional<MockExamStart> known = starts.findByRequestId(requestId);
        int cost = 0;
        if (known.isEmpty()) {
            // Before any point is taken: a refused start throws, an exam already open is simply returned.
            Optional<UUID> open = assessment.openAttempt(packageVersionId);
            if (open.isPresent()) return new MockExamStartResult(open.get(), true, 0);
            cost = access.premium() ? 0 : freePointCost;
        }
        int fee = cost;
        MockExamStart start = transaction.execute(status -> decide(userId, packageVersionId, requestId, fee));
        return switch (start.status()) {
            case STARTED -> new MockExamStartResult(start.attemptId(), false, start.pointCost());
            case CANCELLED -> throw new LearningRequestException(409, "MOCK_START_CANCELLED",
                    "Yêu cầu bắt đầu thi thử này đã bị hủy. Hãy bắt đầu lại.");
            case PENDING -> settle(start);
        };
    }

    /** The database part, under the learner lock: replays a request already seen or commits the new intent. */
    private MockExamStart decide(UUID userId, UUID packageVersionId, UUID requestId, int cost) {
        lock.lock(userId);
        var existing = starts.findByRequestId(requestId);
        if (existing.isPresent()) {
            MockExamStart start = existing.get();
            if (!start.userId().equals(userId) || !start.packageVersionId().equals(packageVersionId)) {
                throw new LearningRequestException(409, "IDEMPOTENCY_KEY_REUSED",
                        "Mã định danh yêu cầu này đã được dùng cho một đề thi khác.");
            }
            return start;
        }
        return starts.createPending(userId, packageVersionId, cost, requestId);
    }

    /**
     * Settles the starts a learner left pending under other requests, so a fee already taken is not charged twice. One
     * that cannot be settled now blocks a new start: the learner is asked to try again.
     */
    private void settleOthers(UUID userId, UUID requestId) {
        for (MockExamStart other : starts.findPending(userId)) {
            if (other.requestId().equals(requestId)) continue;
            try {
                settle(other);
            } catch (MockStartRefusedException | InsufficientPointsException settledAsCancelled) {
                // That start ended without an exam; it no longer stands in the way.
            } catch (LearningRequestException | AccessUnavailableException unsettled) {
                throw new AccessUnavailableException(null);
            }
        }
    }

    private MockExamStartResult settle(MockExamStart start) {
        UUID ledgerEntryId = start.ledgerEntryId();
        if (start.pointCost() > 0 && ledgerEntryId == null) {
            try {
                ledgerEntryId = access.debit(start.userId(), start.pointCost(), DEBIT_REFERENCE_TYPE,
                        start.requestId(), start.requestId().toString(), "Mock exam");
            } catch (InsufficientPointsException insufficient) {
                starts.cancel(start.requestId());
                throw insufficient;
            }
            if (ledgerEntryId == null) throw new AccessUnavailableException(null);
            starts.recordPayment(start.requestId(), ledgerEntryId);
        }

        MockExamClient.Start opened;
        try {
            opened = assessment.start(start.requestId(), start.packageVersionId());
        } catch (MockStartRefusedException refused) {
            cancelAndRefund(start, ledgerEntryId);
            throw refused;
        }
        if (opened.outcome() == MockExamClient.Outcome.ALREADY_OPEN) {
            cancelAndRefund(start, ledgerEntryId);
            return new MockExamStartResult(opened.attemptId(), true, 0);
        }
        starts.markStarted(start.requestId(), opened.attemptId());
        return new MockExamStartResult(opened.attemptId(), false, start.pointCost());
    }

    /** Ends the start and queues the fee's refund in one transaction, so neither happens without the other. */
    private void cancelAndRefund(MockExamStart start, UUID ledgerEntryId) {
        transaction.executeWithoutResult(status -> {
            boolean cancelled = starts.cancel(start.requestId());
            if (cancelled && ledgerEntryId != null && start.pointCost() > 0) {
                rewards.enqueue(NameUuid.v5(REFUND_NAMESPACE, start.requestId().toString()), start.userId(),
                        REFUND_REASON, ledgerEntryId.toString(), start.pointCost());
            }
        });
    }
}