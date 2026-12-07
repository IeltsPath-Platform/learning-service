package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.domain.curriculum.aggregate.LessonProgress;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

/**
 * Completes a lesson that has no exercise block and whose writing blocks (if any) are done; idempotent. A lesson with
 * exercise blocks completes when they pass, and a writing block completes it when it is done, so this is refused while
 * either is outstanding.
 */
@Service
public class CompleteLessonUseCase {
    private final LearnerLock lock;
    private final LessonAccess access;
    private final LessonProgressRepository lessons;
    private final LessonCompletion completion;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public CompleteLessonUseCase(LearnerLock lock, LessonAccess access, LessonProgressRepository lessons,
                                 LessonCompletion completion, PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.access = access;
        this.lessons = lessons;
        this.completion = completion;
    }

    /** Content is read first (the lesson, its topic's lessons, the Practice sets); the rules run under the lock. */
    public UUID execute(UUID userId, UUID lessonId) {
        LessonAccess.Remote remote = access.load(userId, lessonId);
        var practiceSets = completion.practiceSets(lessonId);
        return transaction.execute(status -> complete(userId, lessonId, remote, practiceSets));
    }

    private UUID complete(UUID userId, UUID lessonId, LessonAccess.Remote remote, List<LessonPracticeSet> practiceSets) {
        lock.lock(userId);
        LessonAccess.Context context = access.authorize(userId, remote);
        Lesson lesson = context.lesson();
        if (lesson.blocks().stream().anyMatch(Block::isExercise)) {
            throw new LearningRequestException(409, "LESSON_HAS_EXERCISES", "Bài học này có phần bài tập cần hoàn thành.");
        }
        if (!completion.writingDone(userId, lesson)) {
            throw new LearningRequestException(409, "LESSON_HAS_WRITING",
                    "Bài học này có phần viết cần nộp và được chấm trước khi hoàn thành.");
        }
        LessonProgress progress = access.refresh(userId, lesson, context.progress());
        if (progress.complete(clock.instant())) {
            lessons.save(progress);
            completion.onCompleted(userId, lesson, remote.summaries(), practiceSets);
        }
        return lessonId;
    }
}
