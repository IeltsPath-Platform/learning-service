package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.service.EssayPrompts;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.ExaminerEssaySubmission;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Sends the essay of a lesson's writing block straight to the examiner the learner chose, in place of the AI grade
 * ({@link ExaminerEssaySubmission}). The block is done, and the lesson may complete, only once the review request has been
 * stored: a missing credit or a refusal from Assessment leaves the essay stored without finishing anything. Marking the
 * block done is a second short transaction under the learner's lock; what completing the lesson asks Content for is read
 * before it opens. A resend with the same {@code requestId} runs it again and changes nothing more. A short writing answer
 * has no examiner yet and is refused before anything is stored or spent.
 */
@Service
public class SubmitLessonEssayToExaminerUseCase {
    private final CurriculumContent content;
    private final LessonAccess access;
    private final LearnerLock lock;
    private final WritingSubmissionRepository essays;
    private final EssaySubmissionFlow flow;
    private final ExaminerEssaySubmission examiners;
    private final LessonCompletion completion;
    private final WritingSubmissionViewAssembler view;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    public SubmitLessonEssayToExaminerUseCase(CurriculumContent content, LessonAccess access, LearnerLock lock,
                                              WritingSubmissionRepository essays, EssaySubmissionFlow flow,
                                              ExaminerEssaySubmission examiners, LessonCompletion completion,
                                              WritingSubmissionViewAssembler view,
                                              PlatformTransactionManager transactionManager) {
        this.content = content;
        this.access = access;
        this.lock = lock;
        this.essays = essays;
        this.flow = flow;
        this.examiners = examiners;
        this.completion = completion;
        this.view = view;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public WritingSubmissionResult execute(UUID userId, UUID lessonId, UUID blockId, UUID requestId, String essayText,
                                           UUID examinerId) {
        if (examinerId == null) {
            throw new LearningRequestException(400, "EXAMINER_REQUIRED", "Vui lòng chọn giám khảo chấm bài.");
        }
        flow.requireText(essayText);
        WritingSubmission submission = examiners.send(userId, requestId, examinerId,
                stored -> sameEssay(stored, userId, lessonId, blockId),
                () -> prepare(userId, lessonId, blockId, requestId, essayText),
                stored -> markDone(userId, lessonId, blockId));
        return view.assemble(submission);
    }

    /** The checks and Content reads that come before anything is stored; the returned step stores the essay. */
    private Supplier<WritingSubmission> prepare(UUID userId, UUID lessonId, UUID blockId, UUID requestId,
                                                String essayText) {
        Lesson lesson = content.getLesson(lessonId);
        Block block = lesson.blocks().stream()
                .filter(item -> item.blockId().equals(blockId) && "EXERCISE".equals(item.blockType()))
                .findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy khối bài viết."));
        if (!block.isEssay()) {
            throw new LearningRequestException(409, "NOT_ESSAY_BLOCK", "Khối nội dung này không phải là bài viết luận.");
        }
        // The examiner's result is counted by question id, so a prompt without one is refused before anything is stored.
        EssayPrompt prompt = EssayPrompts.countable(EssayPrompts.of(block.questions().getFirst()));
        HumanReviewUseCase.requireExaminerAvailable(prompt);
        int words = flow.validate(prompt, essayText);
        LessonAccess.Remote remote = access.load(userId, lesson); // Content answers before any transaction or lock
        return () -> store(userId, remote, block, prompt, requestId, essayText, words);
    }

    /** Stores the essay unless a concurrent request with the same id stored it first; that one is returned then. */
    private WritingSubmission store(UUID userId, LessonAccess.Remote remote, Block block, EssayPrompt prompt,
                                    UUID requestId, String essayText, int words) {
        lock.lock(userId);
        Optional<WritingSubmission> existing = essays.findByRequestId(requestId);
        if (existing.isPresent()) return existing.get();
        Lesson lesson = remote.lesson();
        var context = access.authorize(userId, remote);
        access.refresh(userId, lesson, context.progress());
        Instant now = clock.instant();
        for (WritingSubmission grading : essays.findGrading(userId, block.blockId())) {
            // A grading that outlived its request (for example a crash) no longer blocks the block.
            if (!grading.isStale(now.minusSeconds(flow.staleGradingSeconds()))) throw EssaySubmissionFlow.gradingInProgress();
            grading.abandon();
            if (!essays.save(grading)) throw EssaySubmissionFlow.gradingInProgress();
        }
        WritingSubmission submission = WritingSubmission.startLessonForExaminer(UUID.randomUUID(), userId,
                lesson.lessonId(), block.blockId(), requestId, essayText, words, prompt, now);
        if (!essays.save(submission)) throw EssaySubmissionFlow.requestConflict();
        return submission;
    }

    /** The review exists: the block is done. What completing the lesson needs is read first, then one short transaction. */
    private void markDone(UUID userId, UUID lessonId, UUID blockId) {
        completion.readToRecord(userId, lessonId, blockId).ifPresent(facts -> transaction.executeWithoutResult(status -> {
            lock.lock(userId);
            completion.recordWriting(userId, facts, blockId);
        }));
    }

    private static boolean sameEssay(WritingSubmission submission, UUID userId, UUID lessonId, UUID blockId) {
        return submission.userId().equals(userId) && lessonId.equals(submission.lessonId())
                && blockId.equals(submission.blockId())
                && submission.status() == WritingSubmissionStatus.AWAITING_EXAMINER;
    }
}
