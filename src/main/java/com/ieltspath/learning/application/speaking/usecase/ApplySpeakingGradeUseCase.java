package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.learning.application.speaking.port.SpeakingGradingRequestStore;
import com.ieltspath.learning.application.speaking.port.SpeakingGradingRequestStore.Request;
import com.ieltspath.learning.application.speaking.service.SpeakingDailyAllowance;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Records the answer of grading-service on the submission it was asked for, once per request. An answer to a request that
 * is already closed changes nothing, so a repeated delivery is harmless. A grade is stored as PAYMENT_PENDING and the
 * learner's own request charges it ({@link SettleSpeakingSubmissionUseCase}).
 */
@Service
@RequiredArgsConstructor
public class ApplySpeakingGradeUseCase {
    public enum Outcome { GRADED, FAILED, ALREADY_APPLIED, NOT_AWAITED, UNKNOWN_REQUEST }

    /** {@code result} holds the two layers of a stored Speaking result, {@code display} and {@code signals}. */
    public record Grade(Map<String, Object> result, BigDecimal overallBand, String rubricCode, int rubricVersion,
                        String promptChecksum, String promptVersion) { }

    /** {@code grade} is null when the submission was not graded; {@code failureCode} then says why. */
    public record Answer(UUID requestId, Grade grade, String failureCode) {
        public static Answer failed(UUID requestId, String failureCode) {
            return new Answer(requestId, null, failureCode);
        }
    }

    private final SpeakingGradingRequestStore requests;
    private final SpeakingSubmissionRepository submissions;
    private final SpeakingDailyAllowance allowance;

    @Transactional
    public Outcome execute(Answer answer) {
        Request request = requests.lock(answer.requestId()).orElse(null);
        if (request == null) return Outcome.UNKNOWN_REQUEST;
        if (request.finished()) return Outcome.ALREADY_APPLIED;

        Instant now = Instant.now();
        SpeakingSubmission submission = submissions.findForUpdate(request.submissionId()).orElseThrow();
        if (submission.status() != SpeakingSubmissionStatus.GRADING) {
            return withoutGrade(request, Outcome.NOT_AWAITED, Outcome.NOT_AWAITED.name(), now);
        }
        if (answer.grade() == null) {
            String code = answer.failureCode() == null ? SpeakingGradeCompletedV1.GRADING_FAILED : answer.failureCode();
            if (SpeakingGradeCompletedV1.NO_SPEECH.equals(code)) submission.noSpeech(now);
            else submission.needsExaminer(learnerCode(code), now);
            submissions.save(submission);
            return withoutGrade(request, Outcome.FAILED, code, now);
        }
        Grade grade = answer.grade();
        submission.beginGrading(grade.rubricCode(), grade.rubricVersion(), grade.promptChecksum(), grade.promptVersion(), now);
        submission.paymentPending(grade.result(), grade.overallBand(), now);
        submissions.save(submission);
        requests.finish(request.id(), Outcome.GRADED.name(), now);
        return Outcome.GRADED;
    }

    /** A request that ends without a grade does not use up the learner's day. */
    private Outcome withoutGrade(Request request, Outcome outcome, String recorded, Instant now) {
        allowance.giveBack(request.userId(), request.quotaDay());
        requests.finish(request.id(), recorded, now);
        return outcome;
    }

    /** The codes the clients and the examiner fallback know; grading-service already tried again where that could help. */
    private static String learnerCode(String code) {
        return switch (code) {
            case SpeakingGradeCompletedV1.TRANSCRIPT_TOO_LONG -> "TRANSCRIPT_TOO_LONG";
            case SpeakingGradeCompletedV1.RUBRIC_UNAVAILABLE -> "RUBRIC_UNUSABLE";
            case SpeakingGradeCompletedV1.INVALID_RESULT -> "INVALID_GRADE";
            default -> "MAX_ATTEMPTS_REACHED";
        };
    }
}
