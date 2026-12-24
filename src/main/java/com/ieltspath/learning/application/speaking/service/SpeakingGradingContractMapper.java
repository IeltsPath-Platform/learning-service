package com.ieltspath.learning.application.speaking.service;

import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.learning.application.speaking.service.SpeakingHistorySummarizer.HistoryLine;
import com.ieltspath.learning.application.speaking.service.SpeakingHistorySummarizer.LearnerContext;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Turns a completed Speaking submission into the request grading-service reads. The learner's standing goes with it,
 * because grading-service knows nothing about learners.
 */
@Component
public class SpeakingGradingContractMapper {
    /** Ends the routing key of the results Learning asked for. */
    public static final String REQUESTER = "learning";
    private static final String SOURCE = "learning-service";

    private final SpeakingSubmissionRepository submissions;
    private final SpeakingGradingContextCapture contexts;
    private final SpeakingHistorySummarizer history;

    public SpeakingGradingContractMapper(SpeakingSubmissionRepository submissions, SpeakingGradingContextCapture contexts,
                                         SpeakingHistorySummarizer history) {
        this.submissions = submissions;
        this.contexts = contexts;
        this.history = history;
    }

    /** Reads the database only: the questions' context was captured in the learner's own request. */
    public SpeakingGradeRequestedV1 toRequest(UUID requestId, SpeakingSubmission submission, Instant now) {
        SpeakingGradingContext context = contexts.read(submissions.findGradingContext(submission.id()).orElse(null));
        var codes = context.errorTypes().stream().map(SpeakingGradingContext.ErrorOption::code).collect(Collectors.toSet());
        var recordings = submission.recordings().stream().map(recording -> new SpeakingGradeRequestedV1.Recording(
                recording.partNo(), recording.questionNo(),
                recording.questionText() == null ? "" : recording.questionText(), recording.objectKey())).toList();
        var errorTypes = context.errorTypes().stream()
                .map(type -> new SpeakingGradeRequestedV1.ErrorType(type.code(), type.name())).toList();
        return new SpeakingGradeRequestedV1(requestId, SpeakingGradeRequestedV1.EVENT_TYPE, now, SOURCE,
                new SpeakingGradeRequestedV1.Data(REQUESTER, submission.id(), submission.practiceAttemptId(),
                        submission.userId(), submission.scope().name(), false, recordings,
                        learner(history.summarize(submission.userId(), codes, context.knowledgePoints())), errorTypes));
    }

    private static SpeakingGradeRequestedV1.Learner learner(LearnerContext context) {
        return new SpeakingGradeRequestedV1.Learner(
                context.catalog().stream().map(point -> new SpeakingGradeRequestedV1.KnowledgePoint(point.id(),
                        point.code(), point.canDo())).toList(),
                context.history().stream().map(SpeakingGradingContractMapper::history).toList());
    }

    private static SpeakingGradeRequestedV1.History history(HistoryLine line) {
        return new SpeakingGradeRequestedV1.History(line.id(), line.code(), line.source(), line.tier().name(), line.trend(),
                line.recentErrors().stream().map(error -> new SpeakingGradeRequestedV1.ErrorCount(error.code(),
                        error.count())).toList(), line.reviewPending());
    }
}
