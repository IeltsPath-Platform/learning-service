package com.ieltspath.learning.api.writing.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.writing.dto.response.HumanReviewResponse;
import com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Mentor review of the learner's own graded lesson or Practice essays (contract {@code human-review-v1}). */
@RestController
@RequestMapping("/api/learning/writing-submissions/{id}/human-review")
@PreAuthorize("hasRole('CUSTOMER')")
public class HumanReviewController {
    private final CurrentUserProvider currentUser;
    private final HumanReviewUseCase reviews;

    public HumanReviewController(CurrentUserProvider currentUser, HumanReviewUseCase reviews) {
        this.currentUser = currentUser;
        this.reviews = reviews;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Requested request(@PathVariable("id") UUID id, @Valid @RequestBody ChooseExaminer body) {
        return new Requested(reviews.request(currentUser.requireUserId(), id, body.examinerId()), "REQUESTED");
    }

    @GetMapping
    public HumanReviewResponse review(@PathVariable("id") UUID id) {
        UUID userId = currentUser.requireUserId();
        return HumanReviewResponse.of(reviews.review(userId, id), reviews.studyPoints(userId, id),
                reviews.checklistCriteria(userId, id), reviews.optionalChecklistCodes(userId, id));
    }

    /** The examiner the learner chose from the list User Service offers. */
    public record ChooseExaminer(@NotNull UUID examinerId) {}

    public record Requested(UUID reviewSubmissionId, String status) {}
}
