package com.ieltspath.learning.api.speaking.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.speaking.dto.request.CreateSpeakingSubmissionRequest;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.application.speaking.service.SpeakingAvailability;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.speaking.usecase.CompleteSpeakingSubmissionUseCase;
import com.ieltspath.learning.application.speaking.usecase.CreateSpeakingSubmissionUseCase;
import com.ieltspath.learning.application.speaking.usecase.GetSpeakingRecordingUrlUseCase;
import com.ieltspath.learning.application.speaking.usecase.GetSpeakingSubmissionUseCase;
import com.ieltspath.learning.application.speaking.usecase.SettleSpeakingSubmissionUseCase;
import com.ieltspath.learning.application.speaking.usecase.SpeakingExaminerReviewUseCase;
import com.ieltspath.learning.application.speaking.usecase.UploadSpeakingRecordingUseCase;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.UUID;

/**
 * Speaking practice graded by AI. The learner opens a submission (points are checked, nothing is charged), stores one
 * recording per question, then completes it so the grading can start.
 */
@RestController
@RequestMapping("/api/learning/speaking-practice")
@PreAuthorize("hasRole('CUSTOMER')")
@RequiredArgsConstructor
public class SpeakingPracticeController {
    private final CurrentUserProvider currentUser;
    private final CreateSpeakingSubmissionUseCase create;
    private final UploadSpeakingRecordingUseCase upload;
    private final CompleteSpeakingSubmissionUseCase complete;
    private final GetSpeakingSubmissionUseCase get;
    private final SettleSpeakingSubmissionUseCase settle;
    private final SpeakingPracticeSettings settings;
    private final SpeakingAvailability availability;
    private final SpeakingExaminerReviewUseCase examinerReviews;
    private final GetSpeakingRecordingUrlUseCase recordingUrl;

    /** What grading costs and the largest recording accepted, so the confirm dialog can show them before sending. */
    @GetMapping("/terms")
    public Terms terms() {
        return new Terms(availability.isAvailable(), settings.pointCost(), settings.maxRecordingBytes(), settings.retentionDays());
    }

    /** 402 {@code INSUFFICIENT_POINTS} when the balance is under the cost; no file is stored before this succeeds. */
    @PostMapping("/submissions")
    @ResponseStatus(HttpStatus.CREATED)
    public SpeakingSubmissionResult create(@Valid @RequestBody CreateSpeakingSubmissionRequest request) {
        return create.execute(currentUser.requireUserId(), request.requestId(), request.packageVersionId(),
                request.partSectionIds(), request.consent(), request.gradingMode());
    }

    @PutMapping(path = "/submissions/{submissionId}/recordings/{questionVersionId}",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public SpeakingSubmissionResult upload(@PathVariable UUID submissionId, @PathVariable UUID questionVersionId,
                                           @RequestParam("file") MultipartFile file,
                                           @RequestParam(value = "durationMs", required = false) Integer durationMs)
            throws IOException {
        return upload.execute(currentUser.requireUserId(), submissionId, questionVersionId, file.getContentType(),
                file.getBytes(), durationMs);
    }

    @PostMapping("/submissions/{submissionId}/complete")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SpeakingSubmissionResult complete(@PathVariable UUID submissionId) {
        return complete.execute(currentUser.requireUserId(), submissionId);
    }

    /**
     * Charges a graded submission and releases its grade. Only the learner can spend their points, so this runs in
     * their request and not in the grading job. 402 {@code INSUFFICIENT_POINTS} leaves it waiting for a top-up; calling it
     * again is safe because the debit is idempotent.
     */
    @PostMapping("/submissions/{submissionId}/settle")
    public SpeakingSubmissionResult settle(@PathVariable UUID submissionId) {
        return settle.execute(currentUser.requireUserId(), submissionId);
    }

    /**
     * Hands a submission opened for an examiner (all recordings stored) to the examiner the learner chose, spending one
     * examiner credit. 402 when the learner has no credit left, 409 {@code EXAMINER_UNAVAILABLE} when that examiner cannot
     * take it (the learner sends again with another examiner), 409 {@code EXAMINER_REVIEW_PENDING} when an earlier answer to
     * the same test still waits. Sending again is safe: it never spends a second credit or makes a second review.
     */
    @PostMapping("/submissions/{submissionId}/send-to-examiner")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SpeakingSubmissionResult sendToExaminer(@PathVariable UUID submissionId,
                                                   @Valid @RequestBody ChooseExaminer body) {
        return examinerReviews.send(currentUser.requireUserId(), submissionId, body.examinerId());
    }

    /** A short-lived address to listen again to one of the learner's own recordings; 404 for anyone else's or a missing one. */
    @GetMapping("/submissions/{submissionId}/recordings/{questionVersionId}/url")
    public GetSpeakingRecordingUrlUseCase.RecordingUrl recordingUrl(@PathVariable UUID submissionId,
                                                                    @PathVariable UUID questionVersionId) {
        return recordingUrl.execute(currentUser.requireUserId(), submissionId, questionVersionId);
    }

    /** The examiner's review of the answer, or PENDING while no examiner has finished it. */
    @GetMapping("/submissions/{submissionId}/human-review")
    public HumanReviewClient.Review humanReview(@PathVariable UUID submissionId) {
        return examinerReviews.review(currentUser.requireUserId(), submissionId);
    }

    /** A short-lived address to listen to the examiner's recorded model answer for one question (by position) of a finished review. */
    @GetMapping("/submissions/{submissionId}/human-review/model-answers/{index}/url")
    public HumanReviewClient.AudioUrl modelAnswerUrl(@PathVariable UUID submissionId, @PathVariable int index) {
        return examinerReviews.modelAnswerUrl(currentUser.requireUserId(), submissionId, index);
    }

    @GetMapping("/submissions/{submissionId}")
    public SpeakingSubmissionResult get(@PathVariable UUID submissionId) {
        return get.execute(currentUser.requireUserId(), submissionId);
    }

    /** The examiner the learner chose from the list User Service offers. */
    public record ChooseExaminer(@NotNull UUID examinerId) { }

    public record Terms(boolean enabled, int pointCost, long maxRecordingBytes, int retentionDays) { }
}
