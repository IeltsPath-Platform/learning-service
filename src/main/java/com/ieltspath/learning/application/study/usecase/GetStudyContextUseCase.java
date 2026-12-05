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
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
public class GetStudyContextUseCase {
    private final LearnerLock lock;
    private final LessonAccess lessons;
    private final PracticeAccess practice;
    private final PracticeAttemptRepository attempts;
    private final ReviewItemRepository reviews;
    private final CurriculumContent content;

    public GetStudyContextUseCase(LearnerLock lock, LessonAccess lessons, PracticeAccess practice,
            PracticeAttemptRepository attempts, ReviewItemRepository reviews, CurriculumContent content) {
        this.lock = lock;
        this.lessons = lessons;
        this.practice = practice;
        this.attempts = attempts;
        this.reviews = reviews;
        this.content = content;
    }

    @Transactional
    public StudyContextResult execute(UUID userId, String sourceType, UUID sourceId) {
        if (!java.util.Set.of("LESSON", "PRACTICE", "REVIEW").contains(sourceType))
            throw new LearningRequestException(400, "INVALID_SOURCE", "Loại nguồn học không được hỗ trợ.");
        lock.lock(userId);
        LearningContentClient.Lesson lesson;
        switch (sourceType) {
            case "LESSON" -> lesson = lessons.authorizeToRead(userId, sourceId).lesson();
            case "PRACTICE" -> {
                var attempt = attempts.findOwned(userId, sourceId).orElseThrow(GetStudyContextUseCase::notFound);
                if (attempt.submitted()) throw inactive();
                lesson = practice.require(userId, attempt.lessonId());
            }
            case "REVIEW" -> {
                var review = reviews.findOwned(userId, sourceId).orElseThrow(GetStudyContextUseCase::notFound);
                if (review.status() != ReviewStatus.PENDING) throw inactive();
                // Reviews are precisely what can block lesson access; use their own owner/state gate.
                lesson = content.getLesson(review.lessonId());
            }
            default -> throw new IllegalStateException("Validated source type is unsupported");
        }
        UUID courseId = lessons.topic(userId, lesson.topicId()).courseId();
        if (courseId == null) throw notFound();
        return new StudyContextResult(sourceType, sourceId, courseId);
    }

    private static LearningRequestException notFound() {
        return new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy nguồn học.");
    }
    private static LearningRequestException inactive() {
        return new LearningRequestException(409, "STUDY_SOURCE_INACTIVE", "Nguồn học này không còn hoạt động.");
    }
}
