package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Opens a Speaking submission for the recorded answer of an open practice attempt of a lesson. Recording, grading and
 * the charge are those of free Speaking practice; what differs is that this submission keeps the lesson and the attempt,
 * so its grade reaches mastery when the attempt is submitted (and never before). One graded answer per attempt: to answer
 * again the learner starts a new attempt.
 */
@Service
public class CreateLessonSpeakingSubmissionUseCase {
    private final PracticeAttemptRepository attempts;
    private final SpeakingSubmissionRepository submissions;
    private final PracticeAccess access;
    private final CreateSpeakingSubmissionUseCase create;

    public CreateLessonSpeakingSubmissionUseCase(PracticeAttemptRepository attempts,
                                                 SpeakingSubmissionRepository submissions, PracticeAccess access,
                                                 CreateSpeakingSubmissionUseCase create) {
        this.attempts = attempts;
        this.submissions = submissions;
        this.access = access;
        this.create = create;
    }

    public SpeakingSubmissionResult execute(UUID userId, UUID attemptId, UUID requestId, boolean consent) {
        PracticeAttempt attempt = attempts.findOwned(userId, attemptId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy lượt luyện tập."));
        if (attempt.submitted()) {
            throw new LearningRequestException(409, "ATTEMPT_SUBMITTED", "Lượt luyện tập này đã được nộp trước đó.");
        }
        if (attempt.origin() == PracticeOrigin.FREE) {
            throw new LearningRequestException(409, "FREE_PRACTICE_SPEAKING_UNSUPPORTED",
                    "Luyện tập tự do không hỗ trợ nộp bài ghi âm tại đây.");
        }
        access.require(userId, attempt.lessonId());
        boolean replay = submissions.findByRequestId(requestId).isPresent();
        if (!replay && submissions.findLatestForAttempt(userId, attemptId)
                .filter(latest -> latest.status() == SpeakingSubmissionStatus.GRADED).isPresent()) {
            throw new LearningRequestException(409, "SPEAKING_ALREADY_GRADED",
                    "Lượt luyện tập này đã có bài nói được chấm; vui lòng tạo lượt mới để trả lời lại.");
        }
        return create.executeForAttempt(userId, requestId, attempt.packageVersionId(), attempt.lessonId(), attemptId,
                consent);
    }
}
