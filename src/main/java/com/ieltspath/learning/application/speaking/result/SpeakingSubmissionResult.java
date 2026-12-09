package com.ieltspath.learning.application.speaking.result;

import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A Speaking submission as the learner sees it: its state and which questions already have a recording. */
public record SpeakingSubmissionResult(UUID id, UUID packageVersionId, SpeakingScope scope,
                                       SpeakingSubmissionStatus status, int pointCost, String failureCode,
                                       Instant createdAt, List<Recording> recordings, Map<String, Object> result, boolean examinerFallbackAvailable) {
    public SpeakingSubmissionResult(UUID id, UUID packageVersionId, SpeakingScope scope,
                                    SpeakingSubmissionStatus status, int pointCost, String failureCode,
                                    Instant createdAt, List<Recording> recordings, Map<String, Object> result) {
        this(id, packageVersionId, scope, status, pointCost, failureCode, createdAt, recordings, result, false);
    }
    public SpeakingSubmissionResult withExaminerFallbackAvailable(boolean available) {
        return new SpeakingSubmissionResult(id, packageVersionId, scope, status, pointCost, failureCode,
                createdAt, recordings, result, available);
    }

    public SpeakingSubmissionResult(UUID id, UUID packageVersionId, SpeakingScope scope,
                                    SpeakingSubmissionStatus status, int pointCost, String failureCode,
                                    Instant createdAt, List<Recording> recordings) {
        this(id, packageVersionId, scope, status, pointCost, failureCode, createdAt, recordings, null);
    }

    /** Object keys stay on the server: the learner learns only whether a question has its file. */
    public record Recording(UUID questionVersionId, UUID sectionId, int partNo, int questionNo, boolean uploaded,
                            Integer durationMs, String question) {
        public Recording(UUID questionVersionId, UUID sectionId, int partNo, int questionNo, boolean uploaded,
                         Integer durationMs) {
            this(questionVersionId, sectionId, partNo, questionNo, uploaded, durationMs, null);
        }

        static Recording from(SpeakingRecording recording) {
            String question = recording.questionText();
            return new Recording(recording.questionVersionId(), recording.sectionId(), recording.partNo(),
                    recording.questionNo(), recording.isUploaded(), recording.durationMs(),
                    question == null || question.isBlank() ? null : question);
        }
    }

    public static SpeakingSubmissionResult from(SpeakingSubmission submission) {
        return new SpeakingSubmissionResult(submission.id(), submission.packageVersionId(), submission.scope(),
                submission.status(), submission.pointCost(), submission.failureCode(), submission.createdAt(),
                submission.recordings().stream().map(Recording::from).toList(),
                submission.status() == SpeakingSubmissionStatus.GRADED ? learnerDisplay(submission.result()) : null, submission.canRequestExaminerFallback());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> learnerDisplay(Map<String, Object> stored) {
        if (stored == null) return null;
        Object display = stored.get("display");
        return display instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }
}
