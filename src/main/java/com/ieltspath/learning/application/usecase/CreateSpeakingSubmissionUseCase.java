package com.ieltspath.learning.application.usecase;

import com.ieltspath.learning.application.exception.AccessUnavailableException;
import com.ieltspath.learning.application.exception.LearningRequestException;
import com.ieltspath.learning.application.port.AccessClient;
import com.ieltspath.learning.application.port.LearnerLock;
import com.ieltspath.learning.application.result.SpeakingSubmissionResult;
import com.ieltspath.learning.application.service.SpeakingAvailability;
import com.ieltspath.learning.application.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.service.SpeakingTestQuestions;
import com.ieltspath.learning.application.service.SpeakingTestQuestions.Resolved;
import com.ieltspath.learning.domain.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.vo.SpeakingSubmissionStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Opens a Speaking submission, before any file is stored: the learner must have given consent and hold enough points
 * (only read here, the charge comes after grading), and have no other submission waiting. Sending the same
 * {@code requestId} again returns the submission it created. The title of the test, read with its questions, is kept on
 * the submission so the learner's history can name it without asking Content again.
 */
@Service
public class CreateSpeakingSubmissionUseCase {
    private final SpeakingSubmissionRepository submissions;
    private final SpeakingTestQuestions questions;
    private final AccessClient points;
    private final LearnerLock lock;
    private final SpeakingPracticeSettings settings;
    private final SpeakingAvailability availability;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public CreateSpeakingSubmissionUseCase(SpeakingSubmissionRepository submissions, SpeakingTestQuestions questions,
                                           AccessClient points, LearnerLock lock, SpeakingPracticeSettings settings,
                                           SpeakingAvailability availability,
                                           PlatformTransactionManager transactionManager) {
        this.submissions = submissions;
        this.questions = questions;
        this.points = points;
        this.lock = lock;
        this.settings = settings;
        this.availability = availability;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public SpeakingSubmissionResult execute(UUID userId, UUID requestId, UUID packageVersionId,
                                            List<UUID> partSectionIds, boolean consent) {
        requireAvailable(consent);
        Optional<SpeakingSubmission> existing = submissions.findByRequestId(requestId);
        if (existing.isPresent()) return SpeakingSubmissionResult.from(replay(existing.get(), userId, packageVersionId, null));
        Resolved resolved = questions.resolve(packageVersionId, partSectionIds);
        boolean premium = premiumFor(resolved.requiredFeatureKey());
        requireBalance(premium);
        return open(userId, requestId, packageVersionId, resolved, null, null, pointCost(premium));
    }

    /**
     * Opens the submission for a recorded answer inside a lesson's practice attempt. The caller has checked that the
     * attempt is the learner's, open and not free practice; the submission keeps the lesson and the attempt, which is
     * what lets its grade reach mastery when the attempt is submitted.
     */
    public SpeakingSubmissionResult executeForAttempt(UUID userId, UUID requestId, UUID packageVersionId, UUID lessonId,
                                                      UUID attemptId, boolean consent) {
        requireAvailable(consent);
        Optional<SpeakingSubmission> existing = submissions.findByRequestId(requestId);
        if (existing.isPresent()) {
            return SpeakingSubmissionResult.from(replay(existing.get(), userId, packageVersionId, attemptId));
        }
        Resolved resolved = questions.resolveSetItems(packageVersionId);
        boolean premium = premiumFor(resolved.requiredFeatureKey());
        requireBalance(premium);
        return open(userId, requestId, packageVersionId, resolved, lessonId, attemptId, pointCost(premium));
    }

    private void requireAvailable(boolean consent) {
        if (!availability.isAvailable()) {
            throw new LearningRequestException(503, "SPEAKING_GRADING_DISABLED",
                    "Chức năng chấm bài Speaking bằng AI hiện chưa khả dụng.");
        }
        if (!consent) {
            throw new LearningRequestException(422, "CONSENT_REQUIRED", "Cần đồng ý xử lý bản ghi âm để tiếp tục.");
        }
    }

    private SpeakingSubmissionResult open(UUID userId, UUID requestId, UUID packageVersionId, Resolved resolved,
                                          UUID lessonId, UUID attemptId, int pointCost) {
        SpeakingSubmission created = transaction.execute(status -> start(userId, requestId, packageVersionId, resolved,
                lessonId, attemptId, pointCost));
        return SpeakingSubmissionResult.from(created);
    }

    private SpeakingSubmission start(UUID userId, UUID requestId, UUID packageVersionId, Resolved resolved,
                                     UUID lessonId, UUID attemptId, int pointCost) {
        lock.lock(userId);
        Optional<SpeakingSubmission> existing = submissions.findByRequestId(requestId);
        if (existing.isPresent()) return replay(existing.get(), userId, packageVersionId, attemptId);

        Instant now = clock.instant();
        Instant cutoff = now.minusSeconds(settings.uploadStaleSeconds());
        for (SpeakingSubmission active : submissions.findActive(userId)) {
            // A file that was never sent for the same practice attempt (the page was reloaded, or storage failed) is
            // replaced at once; waiting for it to go stale would lock the learner out of the attempt for half an hour.
            boolean unsentForThisAttempt = attemptId != null && active.status() == SpeakingSubmissionStatus.UPLOADING
                    && attemptId.equals(active.practiceAttemptId());
            if (unsentForThisAttempt || active.isStaleUpload(cutoff)) {
                active.abandon(now);
                submissions.save(active);
            } else {
                throw new LearningRequestException(409, "SPEAKING_SUBMISSION_IN_PROGRESS",
                        "Bạn đang có một bài nộp Speaking khác đang chờ chấm.", active.id());
            }
        }
        SpeakingSubmission submission = SpeakingSubmission.start(UUID.randomUUID(), userId, requestId, packageVersionId,
                resolved.scope(), pointCost, now, resolved.questions(), now).withTestTitle(resolved.title());
        if (attemptId != null) submission.forPracticeAttempt(lessonId, attemptId);
        submissions.save(submission);
        return submission;
    }

    private static SpeakingSubmission replay(SpeakingSubmission existing, UUID userId, UUID packageVersionId,
                                             UUID attemptId) {
        if (!existing.userId().equals(userId) || !existing.packageVersionId().equals(packageVersionId)
                || !java.util.Objects.equals(existing.practiceAttemptId(), attemptId)) {
            throw new LearningRequestException(409, "REQUEST_CONFLICT", "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
        }
        return existing;
    }

    private boolean premiumLearner() {
        try {
            return points.premium();
        } catch (AccessUnavailableException exception) {
            return false;
        }
    }

    private boolean premiumFor(String requiredFeatureKey) {
        if (requiredFeatureKey == null) return premiumLearner();
        final boolean premium;
        try {
            premium = points.premium();
        } catch (AccessUnavailableException exception) {
            throw new LearningRequestException(503, "ENTITLEMENT_UNAVAILABLE",
                    "Chưa kiểm tra được gói Premium. Vui lòng thử lại sau.");
        }
        if (!premium) {
            throw new LearningRequestException(403, "PREMIUM_REQUIRED",
                    "Đề này dành cho tài khoản Premium. Nâng cấp để luyện đề này.");
        }
        return true;
    }

    private int pointCost(boolean premium) {
        return premium ? 0 : settings.pointCost();
    }

    private void requireBalance(boolean premium) {
        if (premium) return;
        long balance;
        try {
            balance = points.balance();
        } catch (AccessUnavailableException exception) {
            throw new LearningRequestException(503, "PAYMENT_UNAVAILABLE", "Dịch vụ thanh toán tạm thời không khả dụng.");
        }
        if (balance < settings.pointCost()) {
            throw new LearningRequestException(402, "INSUFFICIENT_POINTS",
                    "Chấm bài cần " + settings.pointCost() + " điểm.");
        }
    }
}
