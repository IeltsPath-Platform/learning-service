package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.speaking.port.SpeakingGradingTrigger;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.application.speaking.service.SpeakingGradingContextCapture;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** Queues the submission for grading once every question has its recording. Completing twice is harmless. */
@Service
public class CompleteSpeakingSubmissionUseCase {
    private final SpeakingSubmissionRepository submissions;
    private final LearnerLock lock;
    private final TransactionTemplate transaction;
    private final GradingContent content;
    private final ObjectMapper json;
    private final SpeakingGradingContextCapture contextCapture;
    private final Clock clock = Clock.systemUTC();
    /** Optional: without it a queued submission is found by the periodic poll instead of at once. */
    private SpeakingGradingTrigger trigger;

    public CompleteSpeakingSubmissionUseCase(SpeakingSubmissionRepository submissions, LearnerLock lock,
                                             PlatformTransactionManager transactionManager) {
        this(submissions, lock, transactionManager, null, new ObjectMapper(), null);
    }

    @Autowired
    public CompleteSpeakingSubmissionUseCase(SpeakingSubmissionRepository submissions, LearnerLock lock,
                                             PlatformTransactionManager transactionManager,
                                             GradingContent content, ObjectMapper json,
                                             SpeakingGradingContextCapture contextCapture) {
        this.submissions = submissions;
        this.lock = lock;
        this.transaction = new TransactionTemplate(transactionManager);
        this.content = content;
        this.json = json;
        this.contextCapture = contextCapture;
    }

    @Autowired(required = false)
    void setTrigger(SpeakingGradingTrigger trigger) { this.trigger = trigger; }

    public SpeakingSubmissionResult execute(UUID userId, UUID submissionId) {
        SpeakingSubmission existing = submissions.findOwned(submissionId, userId)
                .orElseThrow(() -> new LearningRequestException(404, "SPEAKING_SUBMISSION_NOT_FOUND",
                        "Không tìm thấy bài nộp Speaking."));
        if (existing.isForExaminer()) {
            throw new LearningRequestException(409, "NOT_AI_SUBMISSION",
                    "Bài này được gửi cho giáo viên chấm, không chấm bằng AI.", submissionId);
        }
        Map<String, Object> rubricSnapshot = null;
        String gradingContext = null;
        if (existing.status() == SpeakingSubmissionStatus.UPLOADING && existing.hasAllRecordings()
                && existing.rubricSnapshot() == null
                && content != null) {
            LearningContentClient.Rubric rubric = content.getActiveRubric("SPEAKING");
            rubricSnapshot = json.convertValue(rubric, new TypeReference<>() { });
            // The grading job holds no learner token, so everything it needs from Content is captured here.
            if (contextCapture != null) gradingContext = contextCapture.capture();
        }
        Map<String, Object> snapshot = rubricSnapshot;
        String context = gradingContext;
        SpeakingSubmissionResult queued = transaction.execute(status -> {
            lock.lock(userId);
            SpeakingSubmission submission = submissions.findForUpdate(submissionId)
                    .filter(found -> found.userId().equals(userId))
                    .orElseThrow(() -> new LearningRequestException(404, "SPEAKING_SUBMISSION_NOT_FOUND",
                            "Không tìm thấy bài nộp Speaking."));
            if (submission.status() == SpeakingSubmissionStatus.UPLOADING) {
                if (!submission.hasAllRecordings()) {
                    throw new LearningRequestException(422, "SPEAKING_RECORDINGS_MISSING",
                            submission.recordings().isEmpty()
                                    ? "Bài nộp không còn câu hỏi ghi âm. Vui lòng tạo bài nộp mới và ghi âm lại."
                                    : "Còn " + submission.missingRecordings() + " câu hỏi chưa có bản ghi âm. Vui lòng ghi âm đủ các câu rồi gửi lại.", submissionId);
                }
                if (snapshot != null) submission.saveRubricSnapshot(snapshot);
                if (context != null) submissions.saveGradingContext(submissionId, context);
                submission.complete(clock.instant());
                submissions.save(submission);
            } else if (submission.status() == SpeakingSubmissionStatus.ABANDONED) {
                throw new LearningRequestException(409, "SPEAKING_SUBMISSION_ABANDONED",
                        "Lượt tải lên này đã bị hủy; vui lòng tạo bài nộp mới.", submissionId);
            }
            return SpeakingSubmissionResult.from(submission);
        });
        // After the commit, so the worker finds the submission queued. A hint only: the periodic poll is the safety net.
        if (trigger != null && queued != null && queued.status() == SpeakingSubmissionStatus.QUEUED) trigger.wake();
        return queued;
    }
}
