package com.ieltspath.learning.application.assessment.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.assessment.result.TestGradesResult;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reads only the caller's own grading; another learner's attempt looks like one with nothing graded. */
@Service
@RequiredArgsConstructor
public class GetTestGradesUseCase {
    private final PlacementSpeakingJobStore speakingJobs;
    private final AssessmentEssayLookup essays;
    private final ObjectMapper json;

    public TestGradesResult execute(UUID userId, UUID attemptId) {
        return new TestGradesResult(speakingJobs.findOwned(attemptId, userId)
                .map(job -> new TestGradesResult.Speaking(job.status(), read(job.result()),
                        // A job waiting for another try keeps the code of the last one, which is no outcome yet.
                        "FAILED".equals(job.status()) ? job.failureCode() : null))
                .orElse(null),
                essays.results(userId, attemptId).stream().map(this::essay).filter(essay -> essay.grade() != null)
                        .toList());
    }

    private TestEssayGrade essay(String stored) {
        try {
            return json.readValue(stored, TestEssayGrade.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Không đọc được kết quả chấm đã lưu.", exception);
        }
    }

    private Map<String, Object> read(String stored) {
        if (stored == null) return null;
        try {
            return json.readValue(stored, new TypeReference<>() { });
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Không đọc được kết quả chấm đã lưu.", exception);
        }
    }
}
