package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import org.springframework.stereotype.Service;

/**
 * Finishes a graded essay the way its own flow does: a free-writing essay, an essay of a practice attempt, or a lesson
 * essay (revisions included). Debiting needs the learner's own token, because Access only lets a learner debit their own
 * wallet, so an essay that costs points is settled from the learner's request; one that costs nothing (Premium) is
 * settled by the grading job at once.
 */
@Service
public class SettleWritingSubmissionUseCase {
    private final SubmitLessonEssayUseCase lessons;
    private final SubmitPracticeEssayUseCase practice;
    private final SubmitFreeWritingUseCase free;

    public SettleWritingSubmissionUseCase(SubmitLessonEssayUseCase lessons, SubmitPracticeEssayUseCase practice,
                                          SubmitFreeWritingUseCase free) {
        this.lessons = lessons;
        this.practice = practice;
        this.free = free;
    }

    public WritingSubmissionResult settle(WritingSubmission submission) {
        if (submission.isFree()) return free.settle(submission);
        if (submission.practiceAttemptId() != null) return practice.settle(submission);
        return lessons.settle(submission);
    }
}
