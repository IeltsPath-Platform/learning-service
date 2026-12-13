package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.application.speaking.service.SpeakingAvailability;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.speaking.service.SpeakingTestQuestions.Resolved;
import com.ieltspath.learning.application.speaking.service.SpeakingTestQuestions;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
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
    private final SpeakingExaminerReviewUseCase examinerReviews;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public CreateSpeakingSubmissionUseCase(SpeakingSubmissionRepository submissions, SpeakingTestQuestions questions,
                                           AccessClient points, LearnerLock lock, SpeakingPracticeSettings settings,
                                           SpeakingAvailability availability, SpeakingExaminerReviewUseCase examinerReviews,
                                           PlatformTransactionManager transactionManager) {
        this.submissions = submissions;
        this.questions = questions;
        this.points = points;
        this.lock = lock;
        this.settings = settings;
        this.availability = availability;
        this.examinerReviews = examinerReviews;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public SpeakingSubmissionResult execute(UUID userId, UUID requestId, UUID packageVersionId,
                                            List<UUID> partSectionIds, boolean consent) {
        return execute(userId, requestId, packageVersionId, partSectionIds, consent, SpeakingGradingMode.AI);
    }

    /**
     * With {@code EXAMINER} the answer is graded by the examiner the learner will choose after recording: it needs Premium
     * (403 {@code PREMIUM_REQUIRED}, checked now so nobody records for nothing), costs no points and does not depend on
     * the AI being switched on.
     */
    public SpeakingSubmissionResult execute(UUID userId, UUID requestId, UUID packageVersionId,
                                            List<UUID> partSectionIds, boolean consent, SpeakingGradingMode mode) {
        SpeakingGradingMode gradingMode = mode == null ? SpeakingGradingMode.AI : mode;
        if (gradingMode == SpeakingGradingMode.AI) requireAvailable(consent); else requireConsent(consent);
        Optional<SpeakingSubmission> existing = submissions.findByRequestId(requestId);
        if (existing.isPresent()) {
            return SpeakingSubmissionResult.from(replay(existing.get(), userId, packageVersionId, null, gradingMode));
        }
        Resolved resolved = questions.resolve(packageVersionId, partSectionIds);
        if (gradingMode == SpeakingGradingMode.EXAMINER) {
            requirePremiumForExaminer();
            examinerReviews.requireNoPending(userId, packageVersionId, partSectionIds);
            return open(userId, requestId, packageVersionId, resolved, null, null, 0, gradingMode);
        }
        boolean premium = premiumFor(resolved.requiredFeatureKey());
        requireBalance(premium);
        return open(userId, requestId, packageVersionId, resolved, null, null, pointCost(premium), gradingMode);
    }

    /**
     * Opens the submission for a recorded answer inside a lesson's practice attempt. The caller has checked that the
     * attempt is the learner's, open and not free practice; the submission keeps the lesson and the attempt, which is
     * what lets its grade reach mastery when the attempt is submitted.
     */
    public SpeakingSubmissionResult executeForAttempt(UUID userId, UUID requestId, UUID packageVersionId, UUID lessonId,
                                                      UUID attemptId, boolean consent) {
        return executeForAttempt(userId, requestId, packageVersionId, lessonId, attemptId, consent, SpeakingGradingMode.AI);
    }

    /**
     * With {@code EXAMINER} the recorded answer of the attempt is graded by the examiner the learner will choose after
     * recording: Premium only (403 {@code PREMIUM_REQUIRED}), no points, and independent of the AI being switched on. The
     * examiner's grade then counts toward mastery when the attempt is submitted, as an AI grade does.
     */
    public SpeakingSubmissionResult executeForAttempt(UUID userId, UUID requestId, UUID packageVersionId, UUID lessonId,
                                                      UUID attemptId, boolean consent, SpeakingGradingMode mode) {
        SpeakingGradingMode gradingMode = mode == null ? SpeakingGradingMode.AI : mode;
        if (gradingMode == SpeakingGradingMode.AI) requireAvailable(consent); else requireConsent(consent);
        Optional<SpeakingSubmission> existing = submissions.findByRequestId(requestId);
        if (existing.isPresent()) {
            return SpeakingSubmissionResult.from(replay(existing.get(), userId, packageVersionId, attemptId, gradingMode));
        }
        Resolved resolved = questions.resolveSetItems(packageVersionId);
        if (gradingMode == SpeakingGradingMode.EXAMINER) {
            requirePremiumForExaminer();
            return open(userId, requestId, packageVersionId, resolved, lessonId, attemptId, 0, gradingMode);
        }
        boolean premium = premiumFor(resolved.requiredFeatureKey());
        requireBalance(premium);
        return open(userId, requestId, packageVersionId, resolved, lessonId, attemptId, pointCost(premium), gradingMode);
    }

    private void requireAvailable(boolean consent) {
        if (!availability.isAvailable()) {
            throw new LearningRequestException(503, "SPEAKING_GRADING_DISABLED",
                    "Chức năng chấm bài Speaking bằng AI hiện chưa khả dụng.");
        }
        requireConsent(consent);
    }

    private static void requireConsent(boolean consent) {
        if (!consent) {
            throw new LearningRequestException(422, "CONSENT_REQUIRED", "Cần đồng ý xử lý bản ghi âm để tiếp tục.");
        }
    }

    /** Grading by an examiner is a Premium benefit; an unreadable subscription is not taken for "no Premium". */
    private void requirePremiumForExaminer() {
        final boolean premium;
        try {
            premium = points.premium();
        } catch (AccessUnavailableException exception) {
            throw new LearningRequestException(503, "ENTITLEMENT_UNAVAILABLE",
                    "Chưa kiểm tra được gói Premium. Vui lòng thử lại sau.");
        }
        if (!premium) {
            throw new LearningRequestException(403, "PREMIUM_REQUIRED",
                    "Chấm bài bởi giáo viên dành cho tài khoản Premium. Nâng cấp để gửi bài cho giáo viên.");
        }
    }

    private SpeakingSubmissionResult open(UUID userId, UUID requestId, UUID packageVersionId, Resolved resolved,
                                          UUID lessonId, UUID attemptId, int pointCost, SpeakingGradingMode mode) {
        SpeakingSubmission created = transaction.execute(status -> start(userId, requestId, packageVersionId, resolved,
                lessonId, attemptId, pointCost, mode));
        return SpeakingSubmissionResult.from(created);
    }

    private SpeakingSubmission start(UUID userId, UUID requestId, UUID packageVersionId, Resolved resolved,
                                     UUID lessonId, UUID attemptId, int pointCost, SpeakingGradingMode mode) {
        lock.lock(userId);
        Optional<SpeakingSubmission> existing = submissions.findByRequestId(requestId);
        if (existing.isPresent()) return replay(existing.get(), userId, packageVersionId, attemptId, mode);

        Instant now = clock.instant();
        Instant cutoff = now.minusSeconds(settings.uploadStaleSeconds());
        for (SpeakingSubmission active : submissions.findActive(userId)) {
            // A file that was never sent for the same practice attempt, or for free practice (the page was reloaded, or
            // storage failed), is replaced at once; waiting for it to go stale would lock the learner out for half an
            // hour. An upload holds no examiner credit: that is spent only once the submission waits for its examiner.
            boolean unsentForTheSame = active.status() == SpeakingSubmissionStatus.UPLOADING
                    && java.util.Objects.equals(attemptId, active.practiceAttemptId());
            if (unsentForTheSame || active.isStaleUpload(cutoff)) {
                active.abandon(now);
                submissions.save(active);
            } else {
                throw new LearningRequestException(409, "SPEAKING_SUBMISSION_IN_PROGRESS",
                        "Bạn đang có một bài nộp Speaking khác đang chờ chấm.", active.id());
            }
        }
        SpeakingSubmission submission = SpeakingSubmission.start(UUID.randomUUID(), userId, requestId, packageVersionId,
                resolved.scope(), pointCost, now, resolved.questions(), now).withTestTitle(resolved.title())
                .withGradingMode(mode);
        if (attemptId != null) submission.forPracticeAttempt(lessonId, attemptId);
        submissions.save(submission);
        return submission;
    }

    private static SpeakingSubmission replay(SpeakingSubmission existing, UUID userId, UUID packageVersionId,
                                             UUID attemptId, SpeakingGradingMode mode) {
        if (!existing.userId().equals(userId) || !existing.packageVersionId().equals(packageVersionId)
                || !java.util.Objects.equals(existing.practiceAttemptId(), attemptId)
                || existing.gradingMode() != mode) {
            throw new LearningRequestException(409, "REQUEST_CONFLICT", "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
        }
        return existing;
    }

    private boolean premiumFor(String requiredFeatureKey) {
        final boolean premium;
        try {
            premium = points.premium();
        } catch (AccessUnavailableException exception) {
            // Not taken for "no Premium": a Premium learner must not be charged points.
            throw new LearningRequestException(503, "ENTITLEMENT_UNAVAILABLE",
                    "Chưa kiểm tra được gói Premium. Vui lòng thử lại sau.");
        }
        if (requiredFeatureKey == null) return premium;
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
