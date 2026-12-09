package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class GetSpeakingSubmissionUseCase {
    private final SpeakingSubmissionRepository submissions;
    private com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository sends;
    private com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository requests;
    @org.springframework.beans.factory.annotation.Autowired
    void setFallback(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository sends,
                     com.ieltspath.learning.domain.speaking.repository.SpeakingHumanReviewRequestRepository requests) {
        this.sends = sends; this.requests = requests;
    }

    public GetSpeakingSubmissionUseCase(SpeakingSubmissionRepository submissions) {
        this.submissions = submissions;
    }

    public SpeakingSubmissionResult execute(UUID userId, UUID submissionId) {
        return submissions.findOwned(submissionId, userId).map(submission -> SpeakingSubmissionResult.from(submission).withExaminerFallbackAvailable(
                        submission.canRequestExaminerFallback() || (sends != null && submission.isForExaminer()
                        && sends.find(submissionId).isPresent() && requests.findReviewId(submissionId).isEmpty())))
                .orElseThrow(() -> new LearningRequestException(404, "SPEAKING_SUBMISSION_NOT_FOUND",
                        "Không tìm thấy bài nộp Speaking."));
    }
}
