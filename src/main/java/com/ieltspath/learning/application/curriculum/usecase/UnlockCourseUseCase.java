package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.curriculum.port.PendingCourseUnlockWriter;
import com.ieltspath.learning.application.curriculum.result.CourseUnlockResult;
import com.ieltspath.learning.application.curriculum.result.TopicResult;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.entity.LearnerCourseUnlock;
import com.ieltspath.learning.domain.curriculum.exception.UnlockPricingException;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCourseUnlockRepository;
import com.ieltspath.learning.domain.curriculum.service.UnlockPricing;
import com.ieltspath.learning.domain.curriculum.vo.CourseUnlockTarget;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class UnlockCourseUseCase {
    private final LearnerLock lock;
    private final RefreshLearningTopicsUseCase refreshTopics;
    private final LearnerCourseUnlockRepository unlocks;
    private final PendingCourseUnlockWriter intentWriter;
    private final ReconcilePendingCourseUnlocks reconciler;
    private final TransactionTemplate transaction;
    private final UnlockPricing pricing = new UnlockPricing();

    public UnlockCourseUseCase(LearnerLock lock, RefreshLearningTopicsUseCase refreshTopics,
                               LearnerCourseUnlockRepository unlocks, PendingCourseUnlockWriter intentWriter,
                               ReconcilePendingCourseUnlocks reconciler, PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.refreshTopics = refreshTopics;
        this.unlocks = unlocks;
        this.intentWriter = intentWriter;
        this.reconciler = reconciler;
    }

    /**
     * Buys an unlock in steps, and Access is never asked while a transaction or the learner lock is held: the debits still
     * owed and the topic order are read first; one short transaction under the lock decides what to do and commits the
     * {@code PENDING} intent; the debit (idempotent by {@code requestId}) runs with no transaction; the unlock is then
     * activated. When a step after the intent fails, the intent stays {@code PENDING} and a repeat of the request, or the
     * reconciler, settles it.
     */
    public CourseUnlockResult execute(UUID userId, UUID courseId, String requestedTarget, UUID requestId) {
        if (requestId == null) throw new LearningRequestException(400, "IDEMPOTENCY_KEY_REQUIRED",
                "Thiếu mã định danh yêu cầu.");
        CourseUnlockTarget target;
        try {
            target = CourseUnlockTarget.parse(requestedTarget);
        } catch (IllegalArgumentException exception) {
            throw new LearningRequestException(400, "INVALID_UNLOCK_TARGET", "Mục tiêu mở khóa không được hỗ trợ.");
        }

        reconciler.reconcile(userId);
        var sequence = refreshTopics.fetchSequence();
        CourseUnlockTarget requested = target;
        LearnerCourseUnlock pending = transaction.execute(status -> decide(userId, courseId, requested, requestId, sequence));
        if (pending.status() == LearnerCourseUnlock.Status.ACTIVE) return CourseUnlockResult.from(pending);

        try {
            UUID ledgerId = pending.pointCost() == 0 ? null : reconciler.debit(pending);
            unlocks.activate(requestId, ledgerId);
        } catch (InsufficientPointsException exception) {
            intentWriter.cancel(requestId);
            throw exception;
        }
        return unlocks.findByRequestId(requestId).map(CourseUnlockResult::from)
                .orElseThrow(() -> new IllegalStateException("Course unlock was not saved"));
    }

    /**
     * The database part, under the learner lock: replays a request already seen, refuses what cannot be bought, and commits
     * the {@code PENDING} intent. Returns the unlock to pay for, or the one already active for this request.
     */
    private LearnerCourseUnlock decide(UUID userId, UUID courseId, CourseUnlockTarget target, UUID requestId,
                                       List<LearningContentClient.Topic> sequence) {
        lock.lock(userId);
        var existingRequest = unlocks.findByRequestId(requestId);
        if (existingRequest.isPresent() && (!existingRequest.get().userId().equals(userId)
                || !existingRequest.get().courseId().equals(courseId)
                || !java.util.Objects.equals(existingRequest.get().skill(), target.skill()))) {
            throw conflict("IDEMPOTENCY_KEY_REUSED", "Idempotency-Key was used for a different unlock");
        }
        if (existingRequest.isPresent()) {
            LearnerCourseUnlock unlock = existingRequest.get();
            if (unlock.status() == LearnerCourseUnlock.Status.ACTIVE) return unlock;
            if (unlock.status() == LearnerCourseUnlock.Status.PENDING) throw new AccessUnavailableException(null);
            throw new InsufficientPointsException();
        }
        if (!unlocks.findPending(userId).isEmpty()) throw new AccessUnavailableException(null);

        TopicResult.Course course = course(userId, courseId, sequence);
        var owned = unlocks.findActive(userId, courseId);
        boolean comboOwned = owned.stream().anyMatch(LearnerCourseUnlock::combo);
        boolean targetOwned = target == CourseUnlockTarget.COMBO ? comboOwned
                : owned.stream().anyMatch(unlock -> target.skill().equals(unlock.skill()));
        if (comboOwned || targetOwned) throw conflict("ALREADY_UNLOCKED", "Bạn đã mở khóa nội dung này của khóa học.");

        Map<LearningSkill, Integer> paid = new EnumMap<>(LearningSkill.class);
        owned.stream().filter(unlock -> unlock.skill() != null)
                .forEach(unlock -> paid.put(unlock.skill(), unlock.pointCost()));
        int cost;
        try {
            cost = pricing.price(target, course.skillUnlockPoints(), course.comboUnlockPoints(),
                    course.availableSkills(), paid);
        } catch (UnlockPricingException exception) {
            throw switch (exception.code()) {
                case NOT_FOR_SALE -> conflict("NOT_FOR_SALE", "Gói mở khóa này hiện không được bán.");
                case SKILL_NOT_AVAILABLE -> conflict("SKILL_NOT_AVAILABLE", "Khóa học này không có kỹ năng bạn chọn.");
            };
        }
        return intentWriter.createPending(userId, courseId, target.skill(), cost, requestId);
    }

    private TopicResult.Course course(UUID userId, UUID courseId, List<LearningContentClient.Topic> sequence) {
        return refreshTopics.apply(userId, sequence).stream().map(TopicResult::course)
                .filter(java.util.Objects::nonNull).filter(item -> item.courseId().equals(courseId)).findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "COURSE_NOT_FOUND", "Không tìm thấy khóa học."));
    }

    private static LearningRequestException conflict(String code, String detail) {
        return new LearningRequestException(409, code, detail);
    }
}
