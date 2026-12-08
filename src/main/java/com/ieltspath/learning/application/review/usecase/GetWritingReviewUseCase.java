package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.review.result.ReviewResult;
import com.ieltspath.learning.application.review.service.TheoryFocus;
import com.ieltspath.learning.application.review.service.WritingReviewSets;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Opens a Writing review. It starts with a reminder (the theory stage): the point's theory and, when the grade that raised
 * the review quoted one, the learner's own failed sentence. After the reminder it gives one unseen short writing prompt
 * and an open practice attempt to write it in; the learner answers it through the practice essay endpoint and the review
 * is decided by the first graded essay ({@link SubmitWritingReviewUseCase}). When no unseen prompt is left a blocking
 * review becomes optional and an optional one is skipped.
 *
 * <p>Content is read before the transaction and the learner lock; the transaction reads and writes the local database only.
 */
@Service
public class GetWritingReviewUseCase {
    private final CurriculumContent curriculumContent;
    private final LearnerLock lock;
    private final ReviewItemRepository reviews;
    private final WritingReviewSets sets;
    private final TransactionTemplate transaction;
    private final TheoryFocus theoryFocus = new TheoryFocus();

    public GetWritingReviewUseCase(CurriculumContent curriculumContent, LearnerLock lock, ReviewItemRepository reviews,
                                   WritingReviewSets sets, PlatformTransactionManager transactionManager) {
        this.curriculumContent = curriculumContent;
        this.lock = lock;
        this.reviews = reviews;
        this.sets = sets;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public ReviewResult execute(UUID userId, UUID reviewId) {
        for (int retry = 0; retry < 2; retry++) {
            ReviewItem snapshot = ownedReview(userId, reviewId);
            if (!snapshot.isWritingReview()) {
                throw new IllegalArgumentException("Review " + reviewId + " is not a Writing review");
            }
            Prepared prepared = prepare(userId, snapshot);
            ReadResult read = transaction.execute(status -> readUnderLock(userId, reviewId, prepared));
            if (!read.retry()) return read.result();
        }
        throw new LearningRequestException(409, "REVIEW_SET_CLOSED", "Bài ôn tập đã thay đổi trong lúc mở.");
    }

    /** Everything Content answers: the lesson's theory, the open prompt's version, and the next unseen prompt. */
    private Prepared prepare(UUID userId, ReviewItem review) {
        Lesson lesson = null;
        try {
            lesson = curriculumContent.getLesson(review.lessonId());
        } catch (LearningRequestException error) {
            if (error.getStatus() != 404 || !"NOT_FOUND".equals(error.getCode())) throw error;
        }
        TheoryFocus.Focus focus = lesson == null
                ? new TheoryFocus.Focus(List.of(), "NO_LESSON", List.of())
                : theoryFocus.of(lesson, review.knowledgePointId());
        PackageVersion openVersion = null;
        WritingReviewSets.Prompt next = null;
        boolean staleOpenSet = false;
        if (review.status() == ReviewStatus.PENDING && review.stage() == ReviewStage.PRACTICE) {
            if (review.openSet().isPresent()) {
                openVersion = sets.versionOf(review.openSet().orElseThrow()).orElse(null);
                staleOpenSet = openVersion == null;
            }
            if (review.openSet().isEmpty() || staleOpenSet) {
                next = sets.nextPrompt(userId, review.knowledgePointId()).orElse(null);
            }
        }
        return new Prepared(focus, openVersion, next, staleOpenSet, review.stage(), review.status(),
                review.failedSets(), review.openSet().map(ReviewSet::id).orElse(null));
    }

    private ReadResult readUnderLock(UUID userId, UUID reviewId, Prepared prepared) {
        lock.lock(userId);
        ReviewItem review = ownedReview(userId, reviewId);
        if (review.status() != prepared.status() || review.stage() != prepared.stage()
                || review.failedSets() != prepared.failedSets()
                || !Objects.equals(review.openSet().map(ReviewSet::id).orElse(null), prepared.openSetId())) {
            return ReadResult.retryResult();
        }
        TheoryFocus.Focus focus = prepared.focus();
        if (review.status() != ReviewStatus.PENDING) {
            return ReadResult.done(result(review, focus, null, null));
        }
        // The reminder is shown at the theory stage and before the first prompt; only then is the failed sentence needed.
        boolean remindable = review.stage() == ReviewStage.THEORY || review.isFresh();
        Optional<ReviewResult.FailedSentence> failed = remindable ? sets.failedSentence(userId, review) : Optional.empty();
        ReviewResult.FailedEssay failedEssay = remindable ? sets.failedEssay(userId, review).orElse(null) : null;
        boolean reminderHasContent = !focus.theory().isEmpty() || failed.isPresent() || failedEssay != null;

        if (review.stage() == ReviewStage.THEORY) {
            if (reminderHasContent) {
                return ReadResult.done(result(review, focus, null, new ReviewResult.WritingReview(null, failed.orElse(null), failedEssay)));
            }
            // Nothing to remind the learner of: go on to the prompt, which is searched for once the stage has changed.
            review.completeTheory();
            reviews.save(review);
            return ReadResult.retryResult();
        }

        if (review.openSet().isPresent() && !prepared.staleOpenSet()) {
            return ReadResult.done(openPrompt(userId, review, review.openSet().orElseThrow(), prepared));
        }
        if (review.openSet().isPresent()) {
            ReviewSet stale = review.discardOpenSet();
            reviews.deleteOpenSet(userId, reviewId, stale.id());
        }

        WritingReviewSets.Prompt next = prepared.next();
        if (next == null) {
            review.writingPoolExhausted();
            reviews.save(review);
            return ReadResult.done(result(review, focus, null, null));
        }
        if (review.isFresh() && reminderHasContent) {
            review.startWithReminder();
            reviews.save(review);
            return ReadResult.done(result(review, focus, null, new ReviewResult.WritingReview(null, failed.orElse(null), failedEssay)));
        }
        if (reviews.assignedPackageIds(userId).contains(next.set().packageId())) return ReadResult.retryResult();
        ReviewSet assigned = review.assignSet(UUID.randomUUID(), next.set().packageId(), next.set().packageVersionId());
        reviews.save(review);
        PracticeAttempt attempt = sets.attemptFor(userId, review, assigned);
        return ReadResult.done(promptResult(review, focus, assigned, sets.viewOf(attempt, next.version())));
    }

    private ReviewResult openPrompt(UUID userId, ReviewItem review, ReviewSet set, Prepared prepared) {
        PracticeAttempt attempt = sets.attemptFor(userId, review, set);
        return promptResult(review, prepared.focus(), set, sets.viewOf(attempt, prepared.openVersion()));
    }

    private ReviewResult promptResult(ReviewItem review, TheoryFocus.Focus focus, ReviewSet set,
                                      com.ieltspath.learning.application.practice.result.PracticeAttemptView attempt) {
        return result(review, focus, new ReviewResult.ReviewSet(set.id(), set.packageId(), set.packageVersionId(), null,
                null, List.of()), new ReviewResult.WritingReview(attempt, null));
    }

    private ReviewResult result(ReviewItem review, TheoryFocus.Focus focus, ReviewResult.ReviewSet set,
                                ReviewResult.WritingReview writing) {
        return new ReviewResult(review.id(), review.status().name(), review.lessonId(), focus.theory(), set,
                review.knowledgePointId(), review.skill(), review.stage().name(),
                review.theoryReason() == null ? null : review.theoryReason().name(), focus.scope(), review.failedSets(),
                review.blocking() ? ReviewItem.WRITING_FAILED_PROMPT_LIMIT : null, List.of(), ReviewResult.ACTIVE, null,
                review.blocking(), List.of(), null, review.triggerKind(), writing);
    }

    private ReviewItem ownedReview(UUID userId, UUID reviewId) {
        return reviews.findOwned(userId, reviewId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài ôn tập."));
    }

    private record Prepared(TheoryFocus.Focus focus, PackageVersion openVersion, WritingReviewSets.Prompt next,
                            boolean staleOpenSet, ReviewStage stage, ReviewStatus status, int failedSets, UUID openSetId) {}

    private record ReadResult(ReviewResult result, boolean retry) {
        static ReadResult done(ReviewResult result) { return new ReadResult(result, false); }
        static ReadResult retryResult() { return new ReadResult(null, true); }
    }
}
