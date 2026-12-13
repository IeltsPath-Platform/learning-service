package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.gamification.service.GamificationRecorder;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.practice.service.ItemGrading;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.command.SubmitReviewCommand;
import com.ieltspath.learning.application.review.port.ReviewSubmissionLog;
import com.ieltspath.learning.application.review.result.ReviewSubmissionResult;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.service.WritingEvidenceRule;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Decides a Writing review from the learner's first graded essay on the open prompt. The essay itself is written and
 * graded through the practice essay endpoint of the review's attempt; this step reads it, records its evidence as
 * practice (the prompt is new, so it counts once under the counting rule) and lets {@link ReviewItem} close the review,
 * send the learner to the next prompt, or make a blocking review optional. A revision written after the first grade
 * is practice only and never changes the outcome.
 */
@Service
public class SubmitWritingReviewUseCase {
    private final LearnerLock lock;
    private final PracticeContent content;
    private final ReviewItemRepository reviews;
    private final PracticeAttemptRepository attempts;
    private final WritingSubmissionRepository essays;
    private final KnowledgeEvidenceRepository evidence;
    private final ReviewSubmissionLog submissions;
    private final WritingMasteryCounting counting;
    private final QuestionEvents questionEvents;
    private final MasteryProfileUpdater masteryProfiles;
    private final GamificationRecorder gamificationRecorder;
    private final PracticeProgress practice;
    private final TransactionTemplate transaction;
    private final WritingEvidenceRule writingEvidence = new WritingEvidenceRule();

    public SubmitWritingReviewUseCase(LearnerLock lock, PracticeContent content, ReviewItemRepository reviews,
                                      PracticeAttemptRepository attempts, WritingSubmissionRepository essays,
                                      KnowledgeEvidenceRepository evidence, ReviewSubmissionLog submissions,
                                      WritingMasteryCounting counting, QuestionEvents questionEvents,
                                      MasteryProfileUpdater masteryProfiles, GamificationRecorder gamificationRecorder,
                                      PracticeProgress practice, PlatformTransactionManager transactionManager) {
        this.lock = lock;
        this.content = content;
        this.reviews = reviews;
        this.attempts = attempts;
        this.essays = essays;
        this.evidence = evidence;
        this.submissions = submissions;
        this.counting = counting;
        this.questionEvents = questionEvents;
        this.masteryProfiles = masteryProfiles;
        this.gamificationRecorder = gamificationRecorder;
        this.practice = practice;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public ReviewSubmissionResult execute(UUID userId, UUID reviewId, SubmitReviewCommand command) {
        ReviewItem owned = ownedReview(userId, reviewId);
        var saved = submissions.find(command.requestId());
        if (saved.isPresent()) return replay(userId, reviewId, command, saved.get());
        if (owned.status() == ReviewStatus.PENDING && owned.stage() == ReviewStage.THEORY) {
            throw new LearningRequestException(409, "THEORY_REQUIRED",
                    "Vui lòng đọc phần nhắc lại trước khi viết bài ôn tập tiếp theo.");
        }
        if (!owned.acceptsAnswersFor(command.reviewSetId())) throw setClosed();
        ReviewSet set = owned.openSet().orElseThrow();
        if (!command.answers().isEmpty()) {
            throw new LearningRequestException(422, "INVALID_ANSWERS",
                    "Bài ôn tập viết không nhận đáp án trắc nghiệm; hãy nộp bài viết ở lượt luyện tập của đề.");
        }
        Item item = promptOf(set);
        // Content is asked here, with no transaction and no learner lock held.
        List<LessonPracticeSet> practiceSets = content.lessonPracticeSets(owned.lessonId());
        List<LessonPracticeSet> preparedPracticeSets = practiceSets == null ? List.of() : practiceSets;
        return transaction.execute(status -> submitWithinTransaction(userId, reviewId, command, set, item,
                preparedPracticeSets));
    }

    private ReviewSubmissionResult submitWithinTransaction(UUID userId, UUID reviewId, SubmitReviewCommand command,
                                                           ReviewSet preparedSet, Item item,
                                                           List<LessonPracticeSet> practiceSets) {
        lock.lock(userId);
        var saved = submissions.find(command.requestId());
        if (saved.isPresent()) return replay(userId, reviewId, command, saved.get());
        ReviewItem review = ownedReview(userId, reviewId);
        if (review.status() == ReviewStatus.PENDING && review.stage() == ReviewStage.THEORY) {
            throw new LearningRequestException(409, "THEORY_REQUIRED",
                    "Vui lòng đọc phần nhắc lại trước khi viết bài ôn tập tiếp theo.");
        }
        ReviewSet current = review.openSet().orElse(null);
        if (!review.acceptsAnswersFor(command.reviewSetId()) || current == null
                || !current.id().equals(preparedSet.id())
                || !current.packageVersionId().equals(preparedSet.packageVersionId())) {
            throw setClosed();
        }
        PracticeAttempt attempt = attempts.findOpen(userId, current.packageId(),
                com.ieltspath.learning.domain.practice.vo.PracticeOrigin.FREE).orElseThrow(
                SubmitWritingReviewUseCase::setClosed);
        WritingSubmission essay = essays.firstGradedForPractice(userId, attempt.id(), item.questionVersionId())
                .orElseThrow(() -> new LearningRequestException(409, "ESSAY_NOT_GRADED",
                        "Bài viết của bạn chưa được chấm. Hãy nộp bài và đợi kết quả trước khi hoàn tất bài ôn tập."));

        boolean passed = Boolean.TRUE.equals(essay.passed());
        recordEvidence(userId, command, essay, passed);

        ReviewStatus result = review.recordWritingResult(current.id(), command.requestId(), passed);
        ReviewSubmissionResult response = new ReviewSubmissionResult(result.name(), passed, List.of(), null,
                review.stage().name(), review.failedSets(), review.blocking(), gamificationRecorder.current(userId));
        reviews.save(review);
        submissions.save(current.id(), response);
        if (result != ReviewStatus.PENDING || review.justUnblocked()) {
            practice.refreshPassForLesson(userId, review.lessonId(), practiceSets);
        }
        return response;
    }

    /**
     * The first graded essay on a prompt is new writing: it counts once, as practice evidence for the points its grade
     * judged. An essay that judged none of its points writes nothing and so does not take the prompt. The rows are keyed
     * by the essay (the review's attempt is never submitted as a set, so it has no submit request to key them by), which
     * is what lets an accepted AI-result report find and take them back.
     */
    private void recordEvidence(UUID userId, SubmitReviewCommand command, WritingSubmission essay, boolean passed) {
        EssayPrompt prompt = essay.prompt();
        List<UUID> questionPoints = List.copyOf(new LinkedHashSet<>(prompt.knowledgePointIds()));
        var outcome = writingEvidence.derive(questionPoints, prompt.passBand(), passed, essay.grade());
        boolean counted = !outcome.correctByKnowledgePoint().isEmpty()
                && counting.claim(userId, prompt.questionId(), CountedPrompt.Source.PRACTICE, essay.id());
        questionEvents.record(List.of(QuestionAttemptEvent.of(userId, prompt.questionVersionId(), questionPoints, passed,
                null, outcome.dominantErrorCode(), QuestionEventSource.REVIEW_SET, command.requestId(), counted)));
        if (!counted) return;
        List<KnowledgeEvidence> counts = new ArrayList<>();
        outcome.correctByKnowledgePoint().forEach((point, correct) -> counts.add(KnowledgeEvidence.of(point, correct,
                EvidenceSource.PRACTICE_SET, LessonEvidenceReference.forWriting(essay.id(), point))
                .forQuestion(prompt.questionVersionId())));
        Set<UUID> withoutMilestone = new HashSet<>(outcome.criterionKnowledgePoints());
        withoutMilestone.removeAll(questionPoints);
        evidence.append(userId, counts);
        masteryProfiles.recordEvidence(userId, counts, withoutMilestone);
    }

    /** The single essay question of the review's open set. */
    private Item promptOf(ReviewSet set) {
        PackageVersion version;
        try {
            version = content.getPackageVersion(set.packageVersionId());
        } catch (LearningRequestException error) {
            if (error.getStatus() != 404 || !"NOT_FOUND".equals(error.getCode())) throw error;
            throw new LearningRequestException(409, "REVIEW_SET_CLOSED", "Bộ bài ôn tập không còn khả dụng.");
        }
        List<Item> items = ItemGrading.orderedItems(version);
        if (items.size() != 1 || !ItemGrading.isEssay(items.getFirst())) throw setClosed();
        return items.getFirst();
    }

    private static ReviewSubmissionResult replay(UUID userId, UUID reviewId, SubmitReviewCommand command,
                                                 ReviewSubmissionLog.Stored stored) {
        if (!stored.userId().equals(userId) || !stored.reviewId().equals(reviewId)
                || !stored.reviewSetId().equals(command.reviewSetId())) {
            throw new LearningRequestException(409, "REQUEST_CONFLICT",
                    "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
        }
        return stored.response();
    }

    private static LearningRequestException setClosed() {
        return new LearningRequestException(409, "REVIEW_SET_CLOSED", "Bộ bài ôn tập đã đóng.");
    }

    private ReviewItem ownedReview(UUID userId, UUID reviewId) {
        return reviews.findOwned(userId, reviewId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài ôn tập."));
    }
}
