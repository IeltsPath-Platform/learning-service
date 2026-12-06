package com.ieltspath.learning.api.review.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ieltspath.learning.application.review.result.ReviewSubmissionResult;
import com.ieltspath.learning.domain.gamification.vo.GamificationSummary;

import java.util.List;
import com.ieltspath.learning.api.curriculum.dto.response.SubmissionResponse;

/** Every answered set shows its solutions and the audio transcript, passed or not. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReviewSubmissionResponse(String reviewStatus, List<SubmissionResponse.Result> results,
                                       String transcript, String stage, Integer failedSets,
                                       Boolean blocking,
                                       GamificationSummary gamification) {
    public static ReviewSubmissionResponse from(ReviewSubmissionResult result) {
        List<SubmissionResponse.Result> answers = result.results().stream().<SubmissionResponse.Result>map(answer ->
                new SubmissionResponse.SolvedAnswer(answer.questionVersionId(), answer.correct(),
                        answer.correctAnswer(), answer.explanation(), null, answer.error())).toList();
        return new ReviewSubmissionResponse(result.reviewStatus(), answers, result.transcript(), result.stage(),
                result.failedSets(), result.blocking(), result.gamification());
    }
}
