package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.practice.service.ItemGrading;
import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.service.EssayPrompts;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Takes one essay of an open practice attempt for grading, with the same paid flow as a lesson essay: graded by
 * {@code WritingGradingJob} outside any transaction, charged once, resumable with the same {@code requestId}. The essay counts toward the attempt only when
 * the attempt is submitted, so nothing else is recorded here.
 */
@Service
public class SubmitPracticeEssayUseCase {
    private final PracticeAttemptRepository attempts;
    private final PracticeContent content;
    private final PracticeAccess access;
    private final LearnerLock lock;
    private final WritingSubmissionRepository essays;
    private final EssaySubmissionFlow flow;
    private final TransactionTemplate transaction;
    private final WritingSubmissionViewAssembler view;
    private final HumanReviewRequestRepository requests;
    private final ReviewItemRepository reviews;
    private final Clock clock = Clock.systemUTC();
    private com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository fallbackSends;

    @org.springframework.beans.factory.annotation.Autowired
    void setFallbackSends(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository sends) {
        this.fallbackSends = sends;
    }

    public SubmitPracticeEssayUseCase(PracticeAttemptRepository attempts, PracticeContent content,
                                      PracticeAccess access, LearnerLock lock, WritingSubmissionRepository essays,
                                      EssaySubmissionFlow flow, PlatformTransactionManager transactionManager,
                                      WritingSubmissionViewAssembler view, HumanReviewRequestRepository requests,
                                      ReviewItemRepository reviews) {
        this.reviews = reviews;
        this.requests = requests;
        this.attempts = attempts;
        this.content = content;
        this.access = access;
        this.lock = lock;
        this.essays = essays;
        this.flow = flow;
        this.transaction = new TransactionTemplate(transactionManager);
        this.view = view;
    }

    public WritingSubmissionResult execute(UUID userId, UUID attemptId, UUID questionVersionId, UUID requestId,
                                           String essayText) {
        // The word range depends on the prompt (a short writing prompt has its own), so it is checked once the item is known.
        flow.requireText(essayText);

        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        if (existing.isPresent()) {
            WritingSubmission submission = existing.get();
            if (!submission.userId().equals(userId) || !attemptId.equals(submission.practiceAttemptId())
                    || !questionVersionId.equals(submission.prompt().questionVersionId())) {
                throw EssaySubmissionFlow.requestConflict();
            }
            if (submission.status() == WritingSubmissionStatus.GRADED
                    || submission.status() == WritingSubmissionStatus.GRADING) return view.assemble(submission);
            if (submission.status() == WritingSubmissionStatus.PAYMENT_PENDING) return settle(submission);
        }
        boolean premium = flow.premiumLearner();
        boolean unavailable = flow.graderUnavailable();

        PracticeAttempt attempt = owned(userId, attemptId);
        Item item = ItemGrading.orderedItems(content.getPackageVersion(attempt.packageVersionId())).stream()
                .filter(candidate -> candidate.questionVersionId().equals(questionVersionId))
                .filter(ItemGrading::isEssay).findFirst()
                .orElseThrow(() -> new LearningRequestException(409, "NOT_ESSAY_ITEM",
                        "Câu hỏi này không phải là bài viết luận của bộ luyện tập."));
        // The set that counts this essay later identifies its prompt by question id, so one without it is refused now.
        int words = flow.validate(EssayPrompts.countable(EssayPrompts.of(item)), essayText);
        if (!unavailable) flow.requireBalance(premium);

        var lesson = attempt.origin() == com.ieltspath.learning.domain.practice.vo.PracticeOrigin.FREE ? null
                : access.load(attempt.lessonId()); // Content answers before any transaction or lock
        WritingSubmission grading = transaction.execute(status -> {
            WritingSubmission saved = startGrading(userId, attemptId, item, requestId,
                essayText, words, premium, lesson);
            if (unavailable) flow.preserveUnavailable(saved, true);
            return saved;
        });
        if (unavailable) throw EssaySubmissionFlow.gradingUnavailable(grading.id());
        return view.assemble(grading);
    }

    private PracticeAttempt owned(UUID userId, UUID attemptId) {
        PracticeAttempt attempt = attempts.findOwned(userId, attemptId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy lượt luyện tập."));
        if (attempt.submitted()) {
            throw new LearningRequestException(409, "ATTEMPT_SUBMITTED", "Lượt luyện tập này đã được nộp trước đó.");
        }
        return attempt;
    }

    /** Debits a graded essay once and records it GRADED; nothing is debited when it costs nothing. */
    public WritingSubmissionResult settle(WritingSubmission submission) {
        return flow.charge(submission, "practice-writing:" + submission.userId() + ":" + submission.requestId(),
                "Practice essay grading", (charged, ledgerEntryId) -> transaction.execute(
                        status -> finish(charged, ledgerEntryId)));
    }

    private WritingSubmission startGrading(UUID userId, UUID attemptId, Item item, UUID requestId, String essayText,
                                           int words, boolean premium,
                                           com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson lesson) {
        lock.lock(userId);
        PracticeAttempt attempt = owned(userId, attemptId);
        UUID lessonId = attempt.lessonId();
        if (attempt.origin() == com.ieltspath.learning.domain.practice.vo.PracticeOrigin.FREE) {
            // Free practice takes no essays, except the open prompt of a Writing review: that essay belongs to the
            // review's lesson, which the learner has already done, so no lesson access is checked.
            lessonId = reviews.lessonOfOpenWritingSet(userId, attempt.packageId()).orElseThrow(() ->
                    new LearningRequestException(409, "FREE_PRACTICE_ESSAY_UNSUPPORTED",
                            "Luyện tập tự do không hỗ trợ bài viết luận."));
        } else {
            access.require(userId, lesson);
        }
        // The examiner's grade of this question already counts toward mastery; an AI grade on top would count it twice.
        WritingSubmission latest = essays.latestForPractice(userId, attemptId).get(item.questionVersionId());
        if (latest != null && latest.status() == WritingSubmissionStatus.AWAITING_EXAMINER
                && (requests.findReviewId(latest.id()).isPresent()
                    || fallbackSends != null && fallbackSends.find(latest.id()).isPresent())) {
            throw SubmitPracticeEssayToExaminerUseCase.examinerPending(latest.id());
        }
        Instant now = clock.instant();
        boolean gradingInProgress = false;
        for (WritingSubmission grading : essays.findGradingForPractice(userId, attemptId, item.questionVersionId())) {
            if (grading.isStale(now.minusSeconds(flow.staleGradingSeconds()))) {
                grading.abandon();
                if (!essays.save(grading)) gradingInProgress = true;
            } else {
                gradingInProgress = true;
            }
        }
        if (gradingInProgress) throw EssaySubmissionFlow.gradingInProgress();
        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        if (existing.isEmpty()) {
            // A graded essay still waiting for its debit may already have been charged: a second one would be paid again.
            essays.findPaymentPendingForPractice(userId, attemptId, item.questionVersionId()).ifPresent(unpaid -> {
                throw EssaySubmissionFlow.paymentPending(unpaid.id());
            });
            WritingSubmission submission = WritingSubmission.startPractice(UUID.randomUUID(), userId,
                    lessonId, attemptId, requestId, essayText, words, EssayPrompts.of(item),
                    flow.pointCost(premium), now);
            essays.save(submission);
            return submission;
        }
        WritingSubmission submission = existing.get();
        if (submission.status() != WritingSubmissionStatus.FAILED) throw EssaySubmissionFlow.gradingInProgress();
        submission.restart(now, flow.pointCost(premium));
        if (!essays.save(submission)) throw EssaySubmissionFlow.gradingInProgress();
        return submission;
    }

    private WritingSubmissionResult finish(WritingSubmission charged, UUID ledgerEntryId) {
        lock.lock(charged.userId());
        WritingSubmission submission = essays.findForUpdate(charged.id()).orElseThrow();
        if (submission.status() == WritingSubmissionStatus.GRADED) return view.assemble(submission);
        submission.markGraded(ledgerEntryId);
        essays.save(submission);
        return view.assemble(submission);
    }
}
