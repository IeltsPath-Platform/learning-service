package com.ieltspath.learning.api.review.dto.response;

import com.ieltspath.learning.application.review.result.TheoryCheckResult;

import java.util.List;
import java.util.UUID;
import com.ieltspath.learning.api.curriculum.dto.response.SubmissionResponse;

/** Quick-check answers are always shown; the review is back at {@code PRACTICE}. */
public record TheoryCheckResponse(UUID reviewId, int correct, int total, List<SubmissionResponse.SolvedAnswer> results,
                                  String stage) {
    public static TheoryCheckResponse from(TheoryCheckResult result) {
        return new TheoryCheckResponse(result.reviewId(), result.correct(), result.total(), result.results().stream()
                .map(answer -> new SubmissionResponse.SolvedAnswer(answer.questionVersionId(), answer.correct(),
                        answer.correctAnswer(), answer.explanation())).toList(), result.stage());
    }
}
