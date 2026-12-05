package com.ieltspath.learning.application.review.command;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;

public record SubmitReviewCommand(UUID reviewSetId, UUID requestId, List<SubmitExerciseCommand.Answer> answers) {
    public SubmitReviewCommand {
        Objects.requireNonNull(reviewSetId, "reviewSetId is required");
        // Reuse the exercise command's answer checks.
        answers = new SubmitExerciseCommand(requestId, answers).answers();
    }
}
