package com.ieltspath.learning.api.speaking.dto.request;

import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * {@code partSectionIds} are the parts answered; empty means the whole test. {@code consent} must be true: the
 * recordings are sent to a speech service and a language model, or, with {@code gradingMode} EXAMINER, heard by the
 * examiner the learner chooses. {@code gradingMode} is AI when left out.
 */
public record CreateSpeakingSubmissionRequest(@NotNull UUID requestId, @NotNull UUID packageVersionId,
                                              List<UUID> partSectionIds, boolean consent,
                                              SpeakingGradingMode gradingMode) {
    public CreateSpeakingSubmissionRequest(UUID requestId, UUID packageVersionId, List<UUID> partSectionIds,
                                           boolean consent) {
        this(requestId, packageVersionId, partSectionIds, consent, null);
    }
}
