package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.curriculum.result.SubmissionResult;
import com.ieltspath.learning.application.gamification.service.GamificationRecorder;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.mastery.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.application.practice.service.AnswerDurations;
import com.ieltspath.learning.application.practice.service.AnswerSheet;
import com.ieltspath.learning.application.practice.service.ItemGrading;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.command.SubmitReviewCommand;
import com.ieltspath.learning.application.review.port.ReviewSubmissionLog;
import com.ieltspath.learning.application.review.result.ReviewSubmissionResult;
import com.ieltspath.learning.application.review.service.ErrorTrapReviews;
import com.ieltspath.learning.application.review.service.ReviewSettings;
import com.ieltspath.learning.application.review.service.TrapReviewCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.service.RemoteReads;
import com.ieltspath.learning.domain.gamification.vo.GamificationSummary;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.service.AnswerSpecGrader;
import com.ieltspath.learning.domain.practice.service.PassMark;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Grades the open set of a review at the practice stage. Every answered set shows its solutions and transcript; the
 * review's own rules ({@link ReviewItem}) decide DONE, the theory step, or SKIPPED.
 */
@Service
public class SubmitReviewUseCase {
    private final PracticeContent content;
    private final LearnerLock lock;
    private final KnowledgeEvidenceRepository evidence;
    private final ReviewItemRepository reviews;
    private final PracticeAttemptRepository attempts;
    private final ReviewSubmissionLog submissions;
    private final PracticeProgress practice;
    private final QuestionEvents questionEvents;
    private final MasteryProfileUpdater masteryProfiles;
    private final GamificationRecorder gamificationRecorder;
    private final ErrorTrapEvidence errorTrapEvidence;
    private final TrapReviewCompletion trapReviews;
    private final ReviewSettings reviewSettings;
    private final WritingObjectiveFilter writingFilter;
    private final SubmitWritingReviewUseCase writingReview;
    private final TransactionTemplate transaction;
    private final ItemGrading grading = new ItemGrading();

    public SubmitReviewUseCase(PracticeContent content, LearnerLock lock, KnowledgeEvidenceRepository evidence,
                               ReviewItemRepository reviews, PracticeAttemptRepository attempts,
                               ReviewSubmissionLog submissions,
                               PracticeProgress practice, QuestionEvents questionEvents,
                               MasteryProfileUpdater masteryProfiles,
                               GamificationRecorder gamificationRecorder, ErrorTrapEvidence errorTrapEvidence,
                               ReviewSettings reviewSettings, TrapReviewCompletion trapReviews,
                               PlatformTransactionManager transactionManager, WritingObjectiveFilter writingFilter,
                               SubmitWritingReviewUseCase writingReview) {
        this.writingReview = writingReview;
        this.writingFilter = writingFilter;
        this.trapReviews = trapReviews;
        this.reviewSettings = reviewSettings;
        this.gamificationRecorder = gamificationRecorder;
        this.errorTrapEvidence = errorTrapEvidence;
        this.questionEvents = questionEvents;
        this.masteryProfiles = masteryProfiles;
        this.content = content;
        this.lock = lock;
        this.evidence = evidence;
        this.reviews = reviews;
        this.attempts = attempts;
        this.submissions = submissions;
        this.practice = practice;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public ReviewSubmissionResult execute(UUID userId, UUID reviewId, SubmitReviewCommand command) {
        ReviewItem owned = ownedReview(userId, reviewId);
        // A review of a Writing point is decided by an essay, not by graded answers.
        if (owned.isWritingReview()) return writingReview.execute(userId, reviewId, command);
        var saved = submissions.find(command.requestId());
        if (saved.isPresent()) {
            var submission = saved.get();
            if (!submission.userId().equals(userId) || !submission.reviewId().equals(reviewId)
                    || !submission.reviewSetId().equals(command.reviewSetId())) {
                throw new LearningRequestException(409, "REQUEST_CONFLICT", "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
            }
            return submission.response();
        }
        if (owned.status() == ReviewStatus.PENDING && owned.stage() == ReviewStage.THEORY) {
            throw new LearningRequestException(409, "THEORY_REQUIRED", "Vui lòng đọc phần lý thuyết trước khi làm bộ bài tập tiếp theo.");
        }
        if (!owned.acceptsAnswersFor(command.reviewSetId())) {
            throw new LearningRequestException(409, "REVIEW_SET_CLOSED", "Bộ bài ôn tập đã đóng.");
        }
        ReviewSet set = owned.openSet().orElseThrow();
        if (attempts.revealedPackageIds(userId).contains(set.packageId())) {
            throw new LearningRequestException(409, "REVIEW_SET_CLOSED", "Bộ bài ôn tập đã đóng.");
        }
        PackageVersion version;
        try {
            version = content.getPackageVersion(set.packageVersionId());
        } catch (LearningRequestException error) {
            if (error.getStatus() != 404 || !"NOT_FOUND".equals(error.getCode())) throw error;
            throw new LearningRequestException(409, "REVIEW_SET_CLOSED", "Bộ bài ôn tập không còn khả dụng.");
        }
        var graded = grading.grade(version, command.answers(), "Bộ bài ôn tập");
        ErrorTraps trapCatalog = errorTrapEvidence.loadIfNeeded(
                graded.items().stream().anyMatch(item -> item.answerSpec().get("distractors") instanceof Map<?, ?>));
        Map<String, com.ieltspath.learning.application.review.service.ErrorTypeTexts.Text> errorTexts =
                errorTrapEvidence.errorTexts(graded.errorCodes());
        List<LessonPracticeSet> practiceSets = null;
        if (graded.passed() || !owned.blocking()) {
            practiceSets = content.lessonPracticeSets(owned.lessonId());
            if (practiceSets == null) practiceSets = List.of();
        }
        List<LessonPracticeSet> preparedPracticeSets = practiceSets;
        // The question difficulties are the only read of another service the transaction still needs; RemoteReads stops it,
        // reads them with nothing held, and runs it again, so the learner lock is never held across the call.
        Outcome outcome = RemoteReads.run(transaction, reads -> submitWithinTransaction(userId, reviewId, command, set,
                graded, version, trapCatalog, errorTexts, preparedPracticeSets, reads));
        // Error-pattern reviews are an optional extra: they are created after the submission has committed.
        trapReviews.run(userId, outcome.lessonId(), outcome.dueTraps(), null);
        return outcome.response();
    }

    private record Outcome(ReviewSubmissionResult response, UUID lessonId, List<ErrorTrapReviews.DueTrap> dueTraps) { }

    private Outcome submitWithinTransaction(UUID userId, UUID reviewId, SubmitReviewCommand command,
                                                            ReviewSet preparedSet, ItemGrading.Graded graded,
                                                            PackageVersion version,
                                                            ErrorTraps trapCatalog,
                                                            Map<String, com.ieltspath.learning.application.review.service.ErrorTypeTexts.Text> errorTexts,
                                                            List<LessonPracticeSet> practiceSets,
                                                            RemoteReads reads) {
        lock.lock(userId);
        var saved = submissions.find(command.requestId());
        if (saved.isPresent()) {
            var submission = saved.get();
            if (!submission.userId().equals(userId) || !submission.reviewId().equals(reviewId)
                    || !submission.reviewSetId().equals(command.reviewSetId())) {
                throw new LearningRequestException(409, "REQUEST_CONFLICT", "Mã yêu cầu này đã được sử dụng cho một bài nộp khác.");
            }
            return new Outcome(submission.response(), null, List.of());
        }
        ReviewItem review = ownedReview(userId, reviewId);
        if (review.status() == ReviewStatus.PENDING && review.stage() == ReviewStage.THEORY) {
            throw new LearningRequestException(409, "THEORY_REQUIRED", "Vui lòng đọc phần lý thuyết trước khi làm bộ bài tập tiếp theo.");
        }
        ReviewSet currentSet = review.openSet().orElse(null);
        if (!review.acceptsAnswersFor(command.reviewSetId()) || currentSet == null
                || !currentSet.id().equals(preparedSet.id())
                || !currentSet.packageVersionId().equals(preparedSet.packageVersionId())) {
            throw new LearningRequestException(409, "REVIEW_SET_CLOSED", "Bộ bài ôn tập đã đóng.");
        }
        if (attempts.revealedPackageIds(userId).contains(preparedSet.packageId())) {
            throw new LearningRequestException(409, "REVIEW_SET_CLOSED", "Bộ bài ôn tập đã đóng.");
        }
        List<Item> items = graded.items();
        var grades = graded.grades();
        boolean passed = graded.passed();

        // A set is answered once, so every set contributes its first answers as evidence.
        List<KnowledgeEvidence> setAnswers = new ArrayList<>();
        List<QuestionAttemptEvent> setEvents = new ArrayList<>();
        Map<UUID, Long> durations = AnswerDurations.of(command.answers());
        List<SubmissionResult.AnswerResult> results = new ArrayList<>();
        Set<UUID> withoutMilestone = new java.util.HashSet<>();
        for (int index = 0; index < items.size(); index++) {
            Item item = items.get(index);
            AnswerSpecGrader.Grade grade = grades.get(index);
            for (UUID kpId : new LinkedHashSet<>(item.knowledgePointMappings().stream()
                    .map(LearningContentClient.KnowledgePointMapping::knowledgePointId).toList())) {
                setAnswers.add(KnowledgeEvidence.of(kpId, grade.correct(), EvidenceSource.REVIEW_SET,
                        LessonEvidenceReference.forReviewSet(command.requestId(), item.questionVersionId(), kpId))
                        .forQuestion(item.questionVersionId()));
            }
            errorTrapEvidence.append(setAnswers, withoutMilestone,
                    item.answerSpec(), grade.correct(), graded.errorCodes().get(index), item.questionVersionId(),
                    kp -> LessonEvidenceReference.forReviewSet(command.requestId(), item.questionVersionId(), kp),
                    trapCatalog);
            setEvents.add(QuestionAttemptEvent.of(userId, item.questionVersionId(),
                    item.knowledgePointMappings().stream().map(LearningContentClient.KnowledgePointMapping::knowledgePointId)
                            .distinct().toList(),
                    grade.correct(), durations.get(item.questionVersionId()), graded.errorCodes().get(index),
                    QuestionEventSource.REVIEW_SET, command.requestId(), true));
            results.add(new SubmissionResult.AnswerResult(item.questionVersionId(), grade.correct(),
                    grade.correctAnswer(), item.explanation(), null,
                    errorTrapEvidence.feedback(graded.errorCodes().get(index), errorTexts)));
        }
        questionEvents.record(setEvents);
        // Every answer of a review set is objective: a Writing point (not a trap point) is practice, not evidence.
        List<KnowledgeEvidence> counted = writingFilter.keep(setAnswers);
        evidence.append(userId, counted);
        masteryProfiles.recordEvidence(userId, counted, withoutMilestone);
        List<ErrorTrapReviews.DueTrap> dueTraps = errorTrapEvidence.dueReviews(userId, counted);

        ReviewStatus status = review.recordSetResult(preparedSet.id(), command.requestId(), graded.correct(),
                graded.total(), reviewSettings.unblockAfterFailedSets());
        Section first = ItemGrading.orderedSections(version).stream().findFirst().orElse(null);
        String transcript = first != null && first.audio() != null ? first.audio().transcript() : null;
        // Every set is answered once, so each set's correct answers earn XP.
        List<UUID> correctIds = graded.correctQuestionIds();
        GamificationSummary gamification = gamificationRecorder.recordCorrectAnswers(userId, command.requestId(),
                correctIds, () -> reads.get(RemoteReads.key("questionDifficulties", correctIds),
                        () -> gamificationRecorder.difficultiesOf(correctIds)));
        ReviewSubmissionResult response = new ReviewSubmissionResult(status.name(), passed, List.copyOf(results),
                transcript, review.stage().name(), review.failedSets(), review.blocking(), gamification);
        reviews.save(review);
        submissions.save(preparedSet.id(), response);
        if (status != ReviewStatus.PENDING && practiceSets != null) {
            practice.refreshPassForLesson(userId, review.lessonId(), practiceSets);
        }
        return new Outcome(response, review.lessonId(), dueTraps);
    }

    private ReviewItem ownedReview(UUID userId, UUID reviewId) {
        return reviews.findOwned(userId, reviewId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài ôn tập."));
    }

}
