package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.application.writing.port.HumanReviewClient.CreateSpeakingReview;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase;

/**
 * Sends a Speaking answer to the examiner the learner chose, in place of the AI grade. The recordings are stored first, as
 * for the AI; sending then hands the submission to the examiner (AWAITING_EXAMINER), spends one examiner credit in Access
 * and has Assessment queue the review for that examiner only. The credit is idempotent by submission, and Assessment makes
 * one review per request id, so sending again continues the same submission: after a refusal the learner sends it once more,
 * possibly to another examiner, without storing the recordings again. No call holds a database transaction while Access or
 * Assessment answers. Nothing here grades or charges points.
 */
@Service
public class SpeakingExaminerReviewUseCase {
    private com.ieltspath.learning.application.writing.usecase.CloseExaminerFallbackUseCase fallbackClosure;

    @org.springframework.beans.factory.annotation.Autowired
    void setFallbackClosure(com.ieltspath.learning.application.writing.usecase.CloseExaminerFallbackUseCase fallbackClosure) {
        this.fallbackClosure = fallbackClosure;
    }
    private com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository fallbackSends;

    @org.springframework.beans.factory.annotation.Autowired
    void setFallbackSends(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository fallbackSends) {
        this.fallbackSends = fallbackSends;
    }
    private final SpeakingSubmissionRepository submissions;
    private final SpeakingHumanReviewRequestRepository requests;
    private final HumanReviewClient client;
    private final GradingContent content;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public SpeakingExaminerReviewUseCase(SpeakingSubmissionRepository submissions,
                                         SpeakingHumanReviewRequestRepository requests, HumanReviewClient client,
                                         GradingContent content, LearnerLock lock,
                                         PlatformTransactionManager transactionManager) {
        this.submissions = submissions;
        this.requests = requests;
        this.client = client;
        this.content = content;
        this.lock = lock;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public SpeakingSubmissionResult send(UUID userId, UUID submissionId, UUID examinerId) {
        if (examinerId == null) {
            throw new LearningRequestException(400, "EXAMINER_REQUIRED", "Vui lòng chọn giáo viên chấm bài.");
        }
        SpeakingSubmission submission = owned(userId, submissionId);
        Optional<UUID> existing = requests.findReviewId(submissionId);
        if (existing.isPresent()) {
            requireNotCancelled(userId, existing.get());
            return SpeakingSubmissionResult.from(submission);
        }
        if (!submission.isForExaminer()) {
            throw new LearningRequestException(409, "NOT_EXAMINER_SUBMISSION",
                    "Bài này được chấm bằng AI, không thể gửi cho giáo viên.", submissionId);
        }
        if (submission.status() != SpeakingSubmissionStatus.UPLOADING
                && submission.status() != SpeakingSubmissionStatus.AWAITING_EXAMINER) {
            throw new LearningRequestException(409, "NOT_REVIEWABLE",
                    "Lượt nộp này đã kết thúc; vui lòng ghi âm và nộp lại như một bài mới.", submissionId);
        }
        // Sent in place of a failed AI grade: that request may already exist in Assessment, so no second one is made.
        if (fallbackSends != null && fallbackSends.find(submissionId)
                .filter(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.Send::open).isPresent()) {
            throw new LearningRequestException(409, "EXAMINER_REVIEW_PENDING",
                    "Bài nói này đã được gửi đến giáo viên thay cho chấm AI và đang chờ chấm.", submissionId);
        }
        if (!submission.hasAllRecordings()) {
            throw new LearningRequestException(422, "SPEAKING_RECORDINGS_MISSING",
                    submission.recordings().isEmpty()
                            ? "Bài nộp không còn câu hỏi ghi âm. Vui lòng tạo bài nộp mới và ghi âm lại."
                            : "Còn " + submission.missingRecordings() + " câu hỏi chưa có bản ghi âm. Vui lòng ghi âm đủ các câu rồi gửi lại.", submissionId);
        }
        LearningContentClient.Rubric rubric = content.getActiveRubric("SPEAKING");

        SpeakingSubmission waiting = transaction.execute(status -> {
            lock.lock(userId);
            SpeakingSubmission found = submissions.findForUpdate(submissionId)
                    .filter(candidate -> candidate.userId().equals(userId)).orElseThrow(SpeakingExaminerReviewUseCase::notFound);
            found.awaitExaminer(clock.instant());
            submissions.save(found);
            return found;
        });

        // No transaction is open: the credit is spent in Access and the review is made in Assessment.
        boolean charged = client.consumeCredit(submissionId).charged();
        UUID reviewId;
        try {
            CreateSpeakingReview request = prepare(waiting, rubric, examinerId, null);
            reviewId = HumanReviewUseCase.createWithRetry(() -> client.createSpeakingReview(request));
        } catch (LearningRequestException failure) {
            if (charged && HumanReviewUseCase.refused(failure)) refund(submissionId);
            throw failure;
        }
        // A concurrent request may have stored first; both made the same review (one request id), so the stored one stands.
        requests.insert(submissionId, userId, reviewId);
        return SpeakingSubmissionResult.from(waiting);
    }

    /** The examiner's review of the answer, or PENDING while no examiner has finished it. */
    public HumanReviewClient.Review review(UUID userId, UUID submissionId) {
        owned(userId, submissionId);
        UUID reviewId = requests.findReviewId(submissionId).orElseThrow(() -> new LearningRequestException(404,
                "NO_HUMAN_REVIEW", "Bài nói này chưa được gửi cho giáo viên."));
        return client.fetchReview(reviewId, userId);
    }

    /** The examiner's recorded model answer for one question of the learner's own finished review. */
    public HumanReviewClient.AudioUrl modelAnswerUrl(UUID userId, UUID submissionId, int index) {
        owned(userId, submissionId);
        UUID reviewId = requests.findReviewId(submissionId).orElseThrow(() -> new LearningRequestException(404,
                "NO_HUMAN_REVIEW", "Bài nói này chưa được gửi cho giáo viên."));
        return client.modelAnswerUrl(reviewId, index);
    }

    /**
     * The learner gives up a late review whose examiner can no longer be changed: Assessment closes the job, then the credit
     * goes back. Both steps are idempotent, so after a failure the learner asks again and the step that already happened is
     * not repeated.
     */
    public HumanReviewClient.Review cancel(UUID userId, UUID reviewSubmissionId) {
        var fallback = fallbackClosure == null ? java.util.Optional.<com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.Send>empty()
                : fallbackClosure.findReview(userId, reviewSubmissionId, "SPEAKING");
        if (fallback.isPresent()) {
            var cancelled = fallback.get().open() ? client.cancelReview(reviewSubmissionId)
                    : new HumanReviewClient.Review(reviewSubmissionId, "CANCELLED", null, null, null, null, null, null, null, null, true);
            fallbackClosure.cancel(userId, fallback.get(), reviewSubmissionId);
            return cancelled;
        }
        UUID submissionId = requests.findSubmissionId(reviewSubmissionId, userId).orElseThrow(() -> new LearningRequestException(
                404, "NO_HUMAN_REVIEW", "Bài nói này chưa được gửi cho giáo viên."));
        HumanReviewClient.Review cancelled = client.cancelReview(reviewSubmissionId);
        client.refundCredit(submissionId);
        return cancelled;
    }

    /**
     * A new answer for a test whose last answer still waits for its examiner would spend another credit and take another
     * place of the examiner's day: refused with 409 {@code EXAMINER_REVIEW_PENDING} until that review is graded or cancelled.
     * {@code partSectionIds} are the parts of the new answer; none means the whole test. Assessment knows which review is
     * over, so that is asked here, with no transaction open.
     */
    public void requireNoPending(UUID userId, UUID packageVersionId, List<UUID> partSectionIds) {
        for (SpeakingSubmission waiting : submissions.findAwaitingExaminer(userId, packageVersionId)) {
            if (!overlaps(waiting, partSectionIds)) continue;
            Optional<UUID> reviewId = requests.findReviewId(waiting.id());
            if (reviewId.isEmpty()) continue; // Never sent: nothing waits for an examiner.
            String status = client.fetchReview(reviewId.get(), userId).status();
            if (!Set.of("DONE", "CANCELLED").contains(status)) {
                throw new LearningRequestException(409, "EXAMINER_REVIEW_PENDING",
                        "Bài nói này đã được gửi đến giáo viên và đang chờ chấm.", waiting.id());
            }
        }
    }

    /**
     * Where the examiner's review of the submission stands in Assessment (PENDING, DONE, CANCELLED, ...); empty when the
     * submission was never sent to an examiner. Asked with no transaction open.
     */
    public Optional<String> reviewStatus(UUID userId, UUID submissionId) {
        return requests.findReviewId(submissionId).map(reviewId -> client.fetchReview(reviewId, userId).status());
    }

    private static boolean overlaps(SpeakingSubmission waiting, List<UUID> partSectionIds) {
        if (partSectionIds == null || partSectionIds.isEmpty()) return true;
        return waiting.recordings().stream().anyMatch(recording -> partSectionIds.contains(recording.sectionId()));
    }

    /** A cancelled request is not asked again: the credit went back, and the learner sends the answer as a new one. */
    private void requireNotCancelled(UUID userId, UUID reviewId) {
        HumanReviewClient.Review review;
        try {
            review = client.fetchReview(reviewId, userId);
        } catch (LearningRequestException unavailable) {
            return; // A repeated request must not fail only because Assessment cannot be reached right now.
        }
        if (review != null && "CANCELLED".equals(review.status())) {
            throw new LearningRequestException(409, "REVIEW_CANCELLED",
                    "Yêu cầu chấm này đã bị hủy và lượt chấm đã được hoàn lại; vui lòng ghi âm và nộp lại như một bài mới.");
        }
    }

    public static CreateSpeakingReview prepare(SpeakingSubmission submission, LearningContentClient.Rubric rubric,
                                                UUID examinerId, String systemReason) {
        return prepare(submission, rubric, examinerId, systemReason, 1);
    }

    public static CreateSpeakingReview prepare(SpeakingSubmission submission, LearningContentClient.Rubric rubric,
                                                UUID examinerId, String systemReason, int generation) {
        return new CreateSpeakingReview(HumanReviewUseCase.requestId(submission.id(), generation), submission.userId(), submission.id(),
                submission.practiceAttemptId() != null ? "LESSON" : "PRACTICE", stem(submission), reviewRecordings(submission),
                rubric.code(), rubric.version(), examinerId, systemReason);
    }

    private static String stem(SpeakingSubmission submission) {
        return submission.testTitle() == null ? "Speaking" : submission.testTitle();
    }

    private static List<HumanReviewClient.SpeakingRecording> reviewRecordings(SpeakingSubmission submission) {
        return submission.recordings().stream().map(SpeakingExaminerReviewUseCase::reviewRecording).toList();
    }

    private static HumanReviewClient.SpeakingRecording reviewRecording(SpeakingRecording recording) {
        return new HumanReviewClient.SpeakingRecording(recording.partNo(), recording.questionNo(),
                recording.questionText() == null || recording.questionText().isBlank()
                        ? "Part " + recording.partNo() + ", câu " + recording.questionNo() : recording.questionText(),
                recording.objectKey(), recording.durationMs() == null ? 0 : recording.durationMs());
    }

    private SpeakingSubmission owned(UUID userId, UUID submissionId) {
        return submissions.findOwned(submissionId, userId).orElseThrow(SpeakingExaminerReviewUseCase::notFound);
    }

    private static LearningRequestException notFound() {
        return new LearningRequestException(404, "SPEAKING_SUBMISSION_NOT_FOUND", "Không tìm thấy bài nộp Speaking.");
    }

    private void refund(UUID submissionId) {
        try {
            client.refundCredit(submissionId);
        } catch (RuntimeException ignored) {
            // The credit stays with the submission: sending again reuses it, so nothing is spent twice.
        }
    }
}
