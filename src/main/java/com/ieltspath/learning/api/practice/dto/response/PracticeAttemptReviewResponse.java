package com.ieltspath.learning.api.practice.dto.response;

import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.practice.usecase.ReviewPracticeAttemptUseCase;

/** A submitted practice attempt: what it asked and what it scored. */
public record PracticeAttemptReviewResponse(PracticeAttemptView attempt, PracticeSubmissionResponse result) {
    public static PracticeAttemptReviewResponse from(ReviewPracticeAttemptUseCase.Result review) {
        return new PracticeAttemptReviewResponse(review.attempt(), PracticeSubmissionResponse.from(review.result()));
    }
}
