package com.ieltspath.learning.application.assessment.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.domain.shared.repository.DeletedUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Keeps the Speaking of the tests Assessment sends to grading-service and the full detail of each grade, for the learner
 * to read. Nothing else happens here: Assessment decides the test result, and the mastery evidence comes from that result.
 */
@Service
@RequiredArgsConstructor
public class RecordTestSpeakingGradeUseCase {
    /** {@code payload} is the request as it was sent. */
    public record Sent(UUID requestId, UUID attemptId, UUID userId, String payload) { }

    /** {@code display} is null when the test was not graded; {@code failureCode} then says why. */
    public record Answer(UUID requestId, UUID attemptId, UUID userId, Map<String, Object> display, String failureCode,
                         Instant gradedAt) { }

    private static final String NOT_GRADED = "GRADING_FAILED";

    private final PlacementSpeakingJobStore tests;
    private final DeletedUserRepository deletedUsers;
    private final ObjectMapper json;

    public void execute(Sent sent) {
        if (deletedUsers.isDeleted(sent.userId())) return;
        tests.addSent(sent.requestId(), sent.attemptId(), sent.userId(), sent.payload());
    }

    public void execute(Answer answer) {
        if (deletedUsers.isDeleted(answer.userId())) return;
        // Assessment treats a grade without a band as no grade, so the learner is not shown one either.
        boolean graded = answer.display() != null && answer.display().get("overallBand") != null;
        String failureCode = graded ? null : answer.failureCode() == null ? NOT_GRADED : answer.failureCode();
        tests.completeSent(answer.requestId(), answer.attemptId(), answer.userId(), failureCode,
                graded ? write(answer.display()) : null, answer.gradedAt());
    }

    private String write(Map<String, Object> display) {
        try {
            return json.writeValueAsString(display);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("The grade of a test's Speaking could not be written", exception);
        }
    }
}
