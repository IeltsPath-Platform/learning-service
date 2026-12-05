package com.ieltspath.learning.api.review.dto.request;

import com.ieltspath.learning.api.curriculum.dto.request.SubmitExerciseRequest.Answer;
import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.review.command.SubmitReviewCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record SubmitReviewRequest(@NotNull UUID reviewSetId, @NotNull UUID requestId,
                                  @NotNull List<@NotNull @Valid Answer> answers) {
    public SubmitReviewCommand toCommand() {
        return new SubmitReviewCommand(reviewSetId, requestId, answers.stream()
                .map(answer -> new SubmitExerciseCommand.Answer(answer.questionVersionId(), answer.answer(),
                        answer.durationMs())).toList());
    }
}
