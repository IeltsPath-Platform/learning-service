package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.application.speaking.service.SpeakingExaminerGrades;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * Opens a Speaking submission for the recorded answer of an open practice attempt of a lesson. Recording, grading and
 * the charge are those of free Speaking practice; what differs is that this submission keeps the lesson and the attempt,
 * so its grade reaches mastery when the attempt is submitted (and never before). The answer is graded by the AI or, for a
 * Premium learner, by an examiner the learner chooses. One grade per attempt: to answer again the learner starts a new
 * attempt, except when the examiner's request was cancelled (the credit went back), which frees the attempt for a new answer.
 */
@Service
public class CreateLessonSpeakingSubmissionUseCase {
    private com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository fallbackSends;

    @Autowired
    void setFallbackSends(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository sends) {
        this.fallbackSends = sends;
    }
    private final PracticeAttemptRepository attempts;
    private final SpeakingSubmissionRepository submissions;
    private final PracticeAccess access;
    private final CreateSpeakingSubmissionUseCase create;
    private SpeakingExaminerReviewUseCase examinerReviews;
    private SpeakingExaminerGrades examinerGrades;

    public CreateLessonSpeakingSubmissionUseCase(PracticeAttemptRepository attempts,
                                                 SpeakingSubmissionRepository submissions, PracticeAccess access,
                                                 CreateSpeakingSubmissionUseCase create) {
        this.attempts = attempts;
        this.submissions = submissions;
        this.access = access;
        this.create = create;
    }

    @Autowired(required = false)
    void setExaminer(SpeakingExaminerReviewUseCase examinerReviews, SpeakingExaminerGrades examinerGrades) {
        this.examinerReviews = examinerReviews;
        this.examinerGrades = examinerGrades;
    }

    public SpeakingSubmissionResult execute(UUID userId, UUID attemptId, UUID requestId, boolean consent) {
        return execute(userId, attemptId, requestId, consent, SpeakingGradingMode.AI);
    }

    public SpeakingSubmissionResult execute(UUID userId, UUID attemptId, UUID requestId, boolean consent,
                                            SpeakingGradingMode mode) {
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
        if (!replay) requireNoGradeYet(userId, attemptId);
        return create.executeForAttempt(userId, requestId, attempt.packageVersionId(), attempt.lessonId(), attemptId,
                consent, mode);
    }

    /** The attempt already holds a grade, or an examiner still has the answer: a second answer would be a second grade. */
    private void requireNoGradeYet(UUID userId, UUID attemptId) {
        Optional<SpeakingSubmission> latest = submissions.findLatestForAttempt(userId, attemptId);
        if (latest.isEmpty()) return;
        SpeakingSubmission answer = latest.get();
        if (answer.status() == SpeakingSubmissionStatus.GRADED) throw alreadyGraded();
        if (answer.status() != SpeakingSubmissionStatus.AWAITING_EXAMINER) return;
        if (examinerGrades != null && examinerGrades.isGraded(answer.id())) throw alreadyGraded();
        if (fallbackSends != null && fallbackSends.find(answer.id()).isPresent()) {
            throw new LearningRequestException(409, "EXAMINER_REVIEW_PENDING",
                    "Bài nói của lượt luyện tập này đã được gửi cho giáo viên và đang chờ chấm.", answer.id());
        }
        if (examinerReviews == null) return;
        // A cancelled request gave the credit back and ended the review: the learner may answer again.
        Optional<String> review = examinerReviews.reviewStatus(userId, answer.id());
        if (review.isPresent() && !"CANCELLED".equals(review.get())) {
            throw new LearningRequestException(409, "EXAMINER_REVIEW_PENDING",
                    "Bài nói của lượt luyện tập này đã được gửi cho giáo viên và đang chờ chấm.", answer.id());
        }
    }

    private static LearningRequestException alreadyGraded() {
        return new LearningRequestException(409, "SPEAKING_ALREADY_GRADED",
                "Lượt luyện tập này đã có bài nói được chấm; vui lòng tạo lượt mới để trả lời lại.");
    }
}
