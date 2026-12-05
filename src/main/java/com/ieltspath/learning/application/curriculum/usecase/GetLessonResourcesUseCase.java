package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonResources;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * A lesson's summary, slides and documents behind the same gate as reading the lesson. Opening the resources does
 * not start or change the learner's lesson progress.
 */
@Service
public class GetLessonResourcesUseCase {
    private final LearnerLock lock;
    private final LessonAccess access;
    private final LearningContentClient content;
    private final TransactionTemplate transaction;

    public GetLessonResourcesUseCase(LearnerLock lock, LessonAccess access, LearningContentClient content,
                                     PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.access = access;
        this.content = content;
    }

    /** The gate runs under the lock in its own short transaction; the resources are read after it, with none open. */
    public LessonResources execute(UUID userId, UUID lessonId) {
        LessonAccess.Remote remote = access.loadForReading(userId, lessonId);
        transaction.executeWithoutResult(status -> {
            lock.lock(userId);
            access.authorizeToRead(userId, remote);
        });
        return content.getLessonResources(lessonId);
    }
}
