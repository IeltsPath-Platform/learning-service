package com.ieltspath.learning.application.practice.usecase;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.practice.service.PracticeAttemptViewAssembler;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.UUID;

@Service
public class StartPracticeAttemptUseCase {
    private final LearnerLock lock;
    private final PracticeAccess access;
    private final PracticeContent content;
    private final PracticeAttemptRepository attempts;
    private final PracticeAttemptViewAssembler view;
    private final Clock clock = Clock.systemUTC();

    private final TransactionTemplate transaction;
    private final HeartsService hearts;

    public StartPracticeAttemptUseCase(LearnerLock lock, PracticeAccess access, PracticeContent content,
                                       PracticeAttemptRepository attempts, PracticeAttemptViewAssembler view,
                                       HeartsService hearts,
            PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.hearts = hearts;
        this.lock = lock;
        this.access = access;
        this.content = content;
        this.attempts = attempts;
        this.view = view;
    }

    public PracticeAttemptView execute(UUID userId, UUID lessonId, UUID packageId) {
        int heartsMax = hearts.planMax(userId); // Access answers before any transaction opens
        var lesson = access.load(lessonId); // Content answers before any transaction or lock
        var sets = content.lessonPracticeSets(lessonId);
        PracticeAttempt attempt = transaction.execute(status -> executeLocked(userId, lessonId, packageId, heartsMax,
                lesson, sets));
        return view.assemble(attempt, content.getPackageVersion(attempt.packageVersionId()));
    }

    private PracticeAttempt executeLocked(UUID userId, UUID lessonId, UUID packageId, int heartsMax,
                                          LearningContentClient.Lesson lessonFromContent,
                                          java.util.List<LearningContentClient.LessonPracticeSet> sets) {
        lock.lock(userId);
        hearts.requireHearts(userId, heartsMax);
        var lesson = access.require(userId, lessonFromContent);
        var set = sets.stream()
                .filter(item -> item.packageId().equals(packageId)).findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND",
                        "Không tìm thấy bộ bài luyện tập này trong bài học."));
        PracticeAttempt attempt = attempts.findOpen(userId, packageId,
                com.ieltspath.learning.domain.practice.vo.PracticeOrigin.LESSON).orElse(null);
        if (attempt == null) {
            attempt = PracticeAttempt.start(UUID.randomUUID(), userId, lessonId,
                    set.skills().isEmpty() ? lesson.skills() : set.skills(), packageId,
                    set.packageVersionId(), clock.instant());
            attempts.insert(attempt);
        }
        return attempt;
    }
}
