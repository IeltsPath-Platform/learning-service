package com.ieltspath.learning.application.practice.usecase;

import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.practice.service.PracticeAttemptViewAssembler;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.practice.vo.PracticeSubmission;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class GetPracticeAttemptUseCase {
    private final PracticeAttemptRepository attempts;
    private final LearningContentClient content;
    private final PracticeAttemptViewAssembler view;
    private final PracticeAccess access;

    public GetPracticeAttemptUseCase(PracticeAttemptRepository attempts, LearningContentClient content,
                                     PracticeAttemptViewAssembler view, PracticeAccess access) {
        this.attempts = attempts;
        this.content = content;
        this.view = view;
        this.access = access;
    }

    public Result execute(UUID userId, UUID attemptId) {
        var attempt = attempts.findOwned(userId, attemptId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy lượt luyện tập."));
        if (attempt.submitted()) return new Result(null, attempt.response());
        // A free attempt has no lesson to re-check; its owner is already checked above.
        if (attempt.origin() == PracticeOrigin.LESSON) access.require(userId, attempt.lessonId());
        return new Result(view.assemble(attempt, content.getPackageVersion(attempt.packageVersionId())), null);
    }

    public record Result(PracticeAttemptView view, PracticeSubmission submission) {}
}
