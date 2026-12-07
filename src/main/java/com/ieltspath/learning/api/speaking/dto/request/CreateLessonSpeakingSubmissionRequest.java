package com.ieltspath.learning.api.speaking.dto.request;

import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * Opens the recorded answer of a lesson's practice attempt. {@code consent} must be true: the recording is sent to a
 * speech service and a language model, or, with {@code gradingMode} EXAMINER, heard by the examiner the learner chooses.
 * {@code gradingMode} is AI when left out.
 */
public record CreateLessonSpeakingSubmissionRequest(@NotNull UUID requestId, boolean consent,
                                                    SpeakingGradingMode gradingMode) {
    public CreateLessonSpeakingSubmissionRequest(UUID requestId, boolean consent) {
        this(requestId, consent, null);
    }
}
