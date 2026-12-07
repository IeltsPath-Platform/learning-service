package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.curriculum.port.ExerciseSubmissionLog;
import com.ieltspath.learning.application.curriculum.result.LessonResult;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.curriculum.service.LessonViewAssembler;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Opens a lesson behind the lesson gate and shows it with what the learner has earned so far. */
@Service
public class GetLessonUseCase {
    private final LearnerLock lock;
    private final LessonAccess access;
    private final ExerciseSubmissionLog submissions;
    private final WritingSubmissionRepository essays;
    private final LessonViewAssembler view;
    private final CurriculumContent content;
    private final LessonCompletion completion;
    private final TransactionTemplate transaction;

    public GetLessonUseCase(LearnerLock lock, LessonAccess access, ExerciseSubmissionLog submissions,
                            WritingSubmissionRepository essays, LessonViewAssembler view,
                            CurriculumContent content, LessonCompletion completion,
                            PlatformTransactionManager transactionManager) {
        this.content = content;
        this.completion = completion;
        this.transaction = new TransactionTemplate(transactionManager);
        this.lock = lock;
        this.access = access;
        this.submissions = submissions;
        this.essays = essays;
        this.view = view;
    }

    /**
     * Content is read with no transaction open: the lesson summary and the gate's facts first, then (only once the gate
     * lets the learner in) the full lesson with its audio URLs. The gate and the progress write each run under the lock in
     * a short transaction of their own.
     */
    public LessonResult execute(UUID userId, UUID lessonId) {
        LessonAccess.Remote remote = access.loadForReading(userId, lessonId);
        transaction.executeWithoutResult(status -> {
            lock.lock(userId);
            access.authorizeToRead(userId, remote);
        });
        Lesson lesson = content.getLesson(lessonId, true);
        // A writing block that is done but missing from the progress (a completion that was missed) is recorded below;
        // what that needs from Content is read here, with no transaction open.
        Optional<LessonCompletion.Facts> healing = completion.readToHeal(userId, lesson, remote.summaries());
        return transaction.execute(status -> {
            lock.lock(userId);
            // The progress is read again here: another request may have changed it since the gate ran.
            var progress = access.refresh(userId, lesson, null);
            healing.ifPresent(facts -> completion.heal(userId, facts, progress));
            boolean completed = LessonAccess.completed(progress);
            Set<UUID> passed = progress.passedBlockIds();
            var blocks = view.blocks(lesson, passed, completed,
                    essays.summarizeBlocks(userId, lesson.blocks().stream().filter(Block::isEssay).map(Block::blockId)
                            .toList()),
                    submissions.wrongQuestions(userId, lessonId));
            return new LessonResult(lesson.lessonId(), lesson.topicId(), lesson.code(), lesson.title(), lesson.summary(),
                    lesson.sortOrder(), completed ? "COMPLETED" : "AVAILABLE", blocks, lesson.skill(), lesson.skills(),
                    lesson.courseId(), lesson.skillPosition());
        });
    }
}
