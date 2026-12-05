package com.ieltspath.learning.application.practice.usecase;

import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.practice.service.PracticeAttemptViewAssembler;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeSubmission;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Reopens a submitted practice attempt read-only: the questions and essays of the package version it was pinned to,
 * with the saved result. The answers in the result were already shown when the attempt was submitted.
 */
@Service
public class ReviewPracticeAttemptUseCase {
    private final PracticeAttemptRepository attempts;
    private final LearningContentClient content;
    private final PracticeAttemptViewAssembler view;

    public ReviewPracticeAttemptUseCase(PracticeAttemptRepository attempts, LearningContentClient content,
                                        PracticeAttemptViewAssembler view) {
        this.attempts = attempts;
        this.content = content;
        this.view = view;
    }

    /** Content is read with no transaction open; the attempt is one read of its own. */
    public Result execute(UUID userId, UUID attemptId) {
        var attempt = attempts.findOwned(userId, attemptId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy lượt luyện tập."));
        if (!attempt.submitted()) {
            throw new LearningRequestException(409, "ATTEMPT_NOT_SUBMITTED", "Lượt luyện tập này vẫn đang mở.");
        }
        return new Result(view.assemble(attempt, content.getPackageVersion(attempt.packageVersionId())),
                attempt.response());
    }

    public record Result(PracticeAttemptView attempt, PracticeSubmission result) {}
}
