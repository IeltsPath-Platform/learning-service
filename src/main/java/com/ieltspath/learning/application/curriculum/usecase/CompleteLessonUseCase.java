package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.curriculum.service.TopicCompletion;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.aggregate.LessonProgress;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.UUID;

/** Completes a lesson that has no exercise block; idempotent. */
@Service
public class CompleteLessonUseCase {
    private final LearnerLock lock;
    private final LessonAccess access;
    private final LessonProgressRepository lessons;
    private final PracticeProgress practice;
    private final TopicCompletion topicCompletion;
    private final PracticeContent content;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public CompleteLessonUseCase(LearnerLock lock, LessonAccess access, LessonProgressRepository lessons,
                                 PracticeProgress practice, TopicCompletion topicCompletion,
                                 PracticeContent content, PlatformTransactionManager transactionManager) {
        this.content = content;
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.access = access;
        this.lessons = lessons;
        this.practice = practice;
        this.topicCompletion = topicCompletion;
    }

    /** Content is read first (the lesson, its topic's lessons, the Practice sets); the rules run under the lock. */
    public UUID execute(UUID userId, UUID lessonId) {
        LessonAccess.Remote remote = access.load(userId, lessonId);
        var practiceSets = content.lessonPracticeSets(lessonId);
        return transaction.execute(status -> complete(userId, lessonId, remote, practiceSets));
    }

    private UUID complete(UUID userId, UUID lessonId, LessonAccess.Remote remote,
                          java.util.List<LearningContentClient.LessonPracticeSet> practiceSets) {
        lock.lock(userId);
        LessonAccess.Context context = access.authorize(userId, remote);
        Lesson lesson = context.lesson();
        if (lesson.blocks().stream().anyMatch(Block::isExercise)) {
            throw new LearningRequestException(409, "LESSON_HAS_EXERCISES", "Bài học này có phần bài tập cần hoàn thành.");
        }
        LessonProgress progress = access.refresh(userId, lesson, context.progress());
        if (progress.complete(clock.instant())) {
            lessons.save(progress);
            practice.refreshPassForLesson(userId, lesson.lessonId(), practiceSets);
            topicCompletion.onLessonCompleted(userId, lesson.topicId(), remote.summaries());
        }
        return lessonId;
    }
}
