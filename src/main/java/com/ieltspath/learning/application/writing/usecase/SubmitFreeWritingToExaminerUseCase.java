package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.service.EssayPrompts;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.ExaminerEssaySubmission;
import com.ieltspath.learning.application.writing.service.FreeWritingPrompts;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Sends a free-writing essay to the examiner the learner chose, in place of the AI grade. The essay is stored first as
 * AWAITING_EXAMINER, then sent for review: an active Premium subscription enables unlimited requests (402 without one),
 * and Assessment queues it for that examiner (409 when the examiner cannot take it). Nothing here
 * grades or charges points. The credit is idempotent by essay, and Mentor requests are idempotent by essay too, so a
 * resend with the same {@code requestId} continues the same essay: after a refusal the learner sends it again, possibly
 * to another examiner, without storing a second essay. A different {@code requestId} is a new essay: it is refused with
 * 409 {@code EXAMINER_REVIEW_PENDING} while the previous essay for the same prompt still waits for its examiner.
 */
@Service
public class SubmitFreeWritingToExaminerUseCase {
    private final FreeWritingPrompts prompts;
    private final LearnerLock lock;
    private final WritingSubmissionRepository essays;
    private final EssaySubmissionFlow flow;
    private final HumanReviewUseCase reviews;
    private final WritingSubmissionViewAssembler view;
    private final ExaminerEssaySubmission examiners;
    private final Clock clock = Clock.systemUTC();

    public SubmitFreeWritingToExaminerUseCase(FreeWritingPrompts prompts, LearnerLock lock,
                                              WritingSubmissionRepository essays, EssaySubmissionFlow flow,
                                              HumanReviewUseCase reviews, WritingSubmissionViewAssembler view,
                                              ExaminerEssaySubmission examiners) {
        this.prompts = prompts;
        this.lock = lock;
        this.essays = essays;
        this.flow = flow;
        this.reviews = reviews;
        this.view = view;
        this.examiners = examiners;
    }

    public WritingSubmissionResult execute(UUID userId, UUID packageVersionId, UUID questionVersionId, UUID requestId,
                                           String essayText, UUID examinerId) {
        int words = flow.validate(essayText);
        WritingSubmission submission = examiners.send(userId, requestId, examinerId,
                stored -> sameEssay(stored, userId, questionVersionId),
                () -> prepare(userId, packageVersionId, questionVersionId, requestId, essayText, words), null);
        return view.assemble(submission);
    }

    /** The checks and Content reads that come before anything is stored; the returned step stores the essay. */
    private Supplier<WritingSubmission> prepare(UUID userId, UUID packageVersionId, UUID questionVersionId,
                                                UUID requestId, String essayText, int words) {
        // A new essay for a prompt whose last essay still waits for its examiner would spend another credit and take
        // another place of the examiner's day; the learner can send again once the examiner has graded.
        pending(userId, questionVersionId).ifPresent(waiting -> { throw reviewPending(waiting); });
        FreeWritingPrompts.ResolvedPrompt prompt = prompts.resolve(packageVersionId, questionVersionId);
        if (prompt.requiredFeatureKey() != null) {
            final boolean premium;
            try {
                premium = flow.premiumStatus();
            } catch (AccessUnavailableException exception) {
                throw entitlementUnavailable();
            }
            if (!premium) throw premiumRequired();
        }
        Item item = prompt.item();
        return () -> store(userId, item, requestId, essayText, words);
    }

    /**
     * The id of the learner's essay for this prompt that was sent to an examiner and has not been graded yet. Only the newest
     * essay can be waiting: a new one is not accepted until the last is graded or cancelled. Assessment knows which, so
     * that is asked here; no transaction is open.
     */
    public Optional<UUID> pending(UUID userId, UUID questionVersionId) {
        return essays.findLatestSentToExaminer(userId, questionVersionId)
                .filter(sent -> !Set.of("DONE", "CANCELLED").contains(reviews.review(userId, sent.id()).status()))
                .map(WritingSubmission::id);
    }

    private static LearningRequestException reviewPending(UUID submissionId) {
        return new LearningRequestException(409, "EXAMINER_REVIEW_PENDING",
                "Bài viết này đã được gửi đến giáo viên và đang chờ chấm.", submissionId);
    }

    private static LearningRequestException premiumRequired() {
        return new LearningRequestException(403, "PREMIUM_REQUIRED",
                "Đề này dành cho tài khoản Premium. Nâng cấp để luyện đề này.");
    }

    private static LearningRequestException entitlementUnavailable() {
        return new LearningRequestException(503, "ENTITLEMENT_UNAVAILABLE",
                "Chưa kiểm tra được gói Premium. Vui lòng thử lại sau.");
    }

    private static boolean sameEssay(WritingSubmission submission, UUID userId, UUID questionVersionId) {
        return submission.userId().equals(userId) && submission.isFree()
                && submission.status() == WritingSubmissionStatus.AWAITING_EXAMINER
                && questionVersionId.equals(submission.prompt().questionVersionId());
    }

    /** Stores the essay unless a concurrent request with the same id stored it first; that one is returned then. */
    private WritingSubmission store(UUID userId, Item item, UUID requestId, String essayText, int words) {
        lock.lock(userId);
        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        if (existing.isPresent()) return existing.get();
        // An essay of this prompt the AI is still grading may not go to an examiner as well; a grading that outlived its
        // request (for example a crash) no longer counts.
        Instant staleBefore = clock.instant().minusSeconds(flow.staleGradingSeconds());
        if (essays.findGradingFree(userId, item.questionVersionId()).stream().anyMatch(grading -> !grading.isStale(staleBefore))) {
            throw EssaySubmissionFlow.gradingInProgress();
        }
        WritingSubmission submission = WritingSubmission.startFreeForExaminer(UUID.randomUUID(), userId, requestId,
                essayText, words, EssayPrompts.of(item), clock.instant());
        if (!essays.save(submission)) {
            throw new LearningRequestException(409, "REQUEST_CONFLICT", "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
        }
        return submission;
    }
}
