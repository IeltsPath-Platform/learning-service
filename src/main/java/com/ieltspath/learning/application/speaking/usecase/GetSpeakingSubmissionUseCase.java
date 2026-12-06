package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class GetSpeakingSubmissionUseCase {
    private final SpeakingSubmissionRepository submissions;

    public GetSpeakingSubmissionUseCase(SpeakingSubmissionRepository submissions) {
        this.submissions = submissions;
    }

    public SpeakingSubmissionResult execute(UUID userId, UUID submissionId) {
        return submissions.findOwned(submissionId, userId).map(SpeakingSubmissionResult::from)
                .orElseThrow(() -> new LearningRequestException(404, "SPEAKING_SUBMISSION_NOT_FOUND",
                        "Không tìm thấy bài nộp Speaking."));
    }
}
