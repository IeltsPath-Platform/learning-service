package com.ieltspath.learning.api.review.controller;

import com.ieltspath.commonsecurity.authorization.LearnerOnly;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.assessment.dto.response.TestAssignmentResponse;
import com.ieltspath.learning.api.curriculum.dto.request.SubmitExerciseRequest;
import com.ieltspath.learning.api.review.dto.request.SubmitReviewRequest;
import com.ieltspath.learning.api.review.dto.response.ReviewListResponse;
import com.ieltspath.learning.api.review.dto.response.ReviewResponse;
import com.ieltspath.learning.api.review.dto.response.ReviewSubmissionResponse;
import com.ieltspath.learning.api.review.dto.response.TheoryCheckResponse;
import com.ieltspath.learning.application.assessment.usecase.AssignTopicTestUseCase;
import com.ieltspath.learning.application.review.usecase.GetReviewUseCase;
import com.ieltspath.learning.application.review.usecase.ListReviewsUseCase;
import com.ieltspath.learning.application.review.usecase.SubmitReviewUseCase;
import com.ieltspath.learning.application.review.usecase.SubmitTheoryCheckUseCase;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.List;

@RestController
@RequestMapping("/api/learning")
@RequiredArgsConstructor
@LearnerOnly
public class ReviewController {
    private final CurrentUserProvider currentUser;
    private final GetReviewUseCase getReviewUseCase;
    private final SubmitReviewUseCase submitReviewUseCase;
    private final AssignTopicTestUseCase assignTopicTestUseCase;
    private final ListReviewsUseCase listReviewsUseCase;
    private final SubmitTheoryCheckUseCase submitTheoryCheckUseCase;

    @GetMapping("/reviews")
    public List<ReviewListResponse> reviews(@RequestParam(name = "status", defaultValue = "PENDING") ReviewStatus status,
                                            @RequestParam(name = "skill", required = false) LearningSkill skill,
                                            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        if (limit < 1 || limit > 100) {
            throw new LearningRequestException(400, "INVALID_LIMIT", "Giới hạn số lượng phải từ 1 đến 100.");
        }
        return listReviewsUseCase.execute(currentUser.requireUserId(), status, skill, limit).stream()
                .map(ReviewListResponse::from).toList();
    }

    @GetMapping("/reviews/{reviewId}")
    public ReviewResponse review(@PathVariable("reviewId") UUID reviewId) {
        return ReviewResponse.from(getReviewUseCase.execute(currentUser.requireUserId(), reviewId));
    }

    @PostMapping("/reviews/{reviewId}/submissions")
    public ReviewSubmissionResponse submit(@PathVariable("reviewId") UUID reviewId,
                                           @Valid @RequestBody SubmitReviewRequest request) {
        return ReviewSubmissionResponse.from(submitReviewUseCase.execute(
                currentUser.requireUserId(), reviewId, request.toCommand()));
    }

    @PostMapping("/reviews/{reviewId}/theory-check")
    public TheoryCheckResponse theoryCheck(@PathVariable("reviewId") UUID reviewId,
                                           @Valid @RequestBody SubmitExerciseRequest request) {
        return TheoryCheckResponse.from(submitTheoryCheckUseCase.execute(
                currentUser.requireUserId(), reviewId, request.toCommand()));
    }

    @PostMapping("/topics/{id}/test-assignments")
    public TestAssignmentResponse assignTest(@PathVariable("id") UUID topicId) {
        return TestAssignmentResponse.from(assignTopicTestUseCase.execute(currentUser.requireUserId(), topicId));
    }
}
