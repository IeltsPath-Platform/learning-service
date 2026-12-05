package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.study.result.StudyContextResult;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

@Service
public class GetStudyContextUseCase {
    private final LearnerLock lock;
    private final LessonAccess lessons;
    private final PracticeAccess practice;
    private final PracticeAttemptRepository attempts;
    private final ReviewItemRepository reviews;
    private final CurriculumContent content;
    private final TransactionTemplate transaction;

    public GetStudyContextUseCase(LearnerLock lock, LessonAccess lessons, PracticeAccess practice,
            PracticeAttemptRepository attempts, ReviewItemRepository reviews, CurriculumContent content,
            PlatformTransactionManager transactionManager) {
        this.lock = lock;
        this.lessons = lessons;
        this.practice = practice;
        this.attempts = attempts;
        this.reviews = reviews;
        this.content = content;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * The source is checked and its lesson read from Content before the learner lock and a transaction open; the
     * checks that depend on the learner's state then run again under the lock in a short transaction.
     */
    public StudyContextResult execute(UUID userId, String sourceType, UUID sourceId) {
        if (!java.util.Set.of("LESSON", "PRACTICE", "REVIEW").contains(sourceType))
            throw new LearningRequestException(400, "INVALID_SOURCE", "Loại nguồn học không được hỗ trợ.");
        LessonAccess.Remote remote = "LESSON".equals(sourceType) ? lessons.loadForReading(userId, sourceId) : null;
        LearningContentClient.Lesson lesson = switch (sourceType) {
            case "LESSON" -> remote.lesson();
            case "PRACTICE" -> practice.load(requireActiveAttempt(userId, sourceId).lessonId());
            default -> content.getLesson(requireActiveReview(userId, sourceId).lessonId());
        };
        List<LearningContentClient.Topic> sequence = remote != null && remote.sequence() != null ? remote.sequence()
                : lessons.sequenceForTopic(userId, lesson.topicId());
        return transaction.execute(status -> {
            lock.lock(userId);
            switch (sourceType) {
                case "LESSON" -> lessons.authorizeToRead(userId, remote);
                case "PRACTICE" -> practice.require(userId, lesson);
                default -> { }
            }
            // The source can have been used up since it was first read.
            if ("PRACTICE".equals(sourceType)) requireActiveAttempt(userId, sourceId);
            if ("REVIEW".equals(sourceType)) requireActiveReview(userId, sourceId);
            UUID courseId = lessons.topic(userId, lesson.topicId(), sequence).courseId();
            if (courseId == null) throw notFound();
            return new StudyContextResult(sourceType, sourceId, courseId);
        });
    }

    private com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt requireActiveAttempt(UUID userId, UUID attemptId) {
        var attempt = attempts.findOwned(userId, attemptId).orElseThrow(GetStudyContextUseCase::notFound);
        if (attempt.submitted()) throw inactive();
        return attempt;
    }

    private com.ieltspath.learning.domain.review.aggregate.ReviewItem requireActiveReview(UUID userId, UUID reviewId) {
        // Reviews are precisely what can block lesson access; use their own owner/state gate.
        var review = reviews.findOwned(userId, reviewId).orElseThrow(GetStudyContextUseCase::notFound);
        if (review.status() != ReviewStatus.PENDING) throw inactive();
        return review;
    }

    private static LearningRequestException notFound() {
        return new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy nguồn học.");
    }
    private static LearningRequestException inactive() {
        return new LearningRequestException(409, "STUDY_SOURCE_INACTIVE", "Nguồn học này không còn hoạt động.");
    }
}
