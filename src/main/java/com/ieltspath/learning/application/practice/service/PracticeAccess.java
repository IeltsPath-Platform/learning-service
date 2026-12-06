package com.ieltspath.learning.application.practice.service;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.curriculum.service.LessonAccessGate;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import org.springframework.stereotype.Component;

import java.util.UUID;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;

@Component
public class PracticeAccess {
    private final CurriculumContent content;
    private final LessonProgressRepository lessons;
    private final ReviewItemRepository reviews;

    public PracticeAccess(CurriculumContent content, LessonProgressRepository lessons, ReviewItemRepository reviews) {
        this.content = content;
        this.lessons = lessons;
        this.reviews = reviews;
    }

    public LearningContentClient.Lesson require(UUID userId, UUID lessonId) {
        return require(userId, load(lessonId));
    }

    /** The lesson from Content; read before the caller opens a transaction or takes the learner lock. */
    public LearningContentClient.Lesson load(UUID lessonId) {
        return content.getLesson(lessonId);
    }

    /** The database rules for opening Practice on a lesson already read from Content. */
    public LearningContentClient.Lesson require(UUID userId, LearningContentClient.Lesson lesson) {
        UUID lessonId = lesson.lessonId();
        if (!completed(userId, lessonId)) {
            throw new LearningRequestException(409, "PRACTICE_LOCKED",
                    "Vui lòng hoàn thành bài học trước khi luyện tập.");
        }
        var pending = LessonAccessGate.blocking(reviews.findPending(userId), lesson.skills());
        if (!pending.isEmpty()) throw new LearningGateException("REVIEW_REQUIRED", pending);
        return lesson;
    }

    public boolean completed(UUID userId, UUID lessonId) {
        return lessons.find(userId, lessonId).map(LessonAccess::completed).orElse(false);
    }
}
