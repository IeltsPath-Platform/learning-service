package com.ieltspath.learning.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.port.AssessmentEssayLookup;
import com.ieltspath.learning.application.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.result.TestEssayGrade;
import com.ieltspath.learning.domain.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.vo.AiResultSubjectType;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Finds the AI grading result a report names, for the learner who owns it. Another learner's result is not found. */
@Component
public class AiResultSubjects {
    private final WritingSubmissionRepository essays;
    private final SpeakingSubmissionRepository speaking;
    private final AssessmentEssayLookup assessmentEssays;
    private final PlacementSpeakingJobStore placementSpeaking;
    private final ObjectMapper json;

    public AiResultSubjects(WritingSubmissionRepository essays, SpeakingSubmissionRepository speaking,
                            AssessmentEssayLookup assessmentEssays, PlacementSpeakingJobStore placementSpeaking,
                            ObjectMapper json) {
        this.essays = essays;
        this.speaking = speaking;
        this.assessmentEssays = assessmentEssays;
        this.placementSpeaking = placementSpeaking;
        this.json = json;
    }

    public Optional<ReportedResult> find(UUID ownerId, AiResultSubjectType type, UUID subjectId) {
        return switch (type) {
            case WRITING_SUBMISSION -> essays.findOwned(subjectId, ownerId).map(ReportedResult.Writing::new);
            case SPEAKING_SUBMISSION -> speaking.findOwned(subjectId, ownerId).map(ReportedResult.Speaking::new);
            case ASSESSMENT_ESSAY -> assessmentEssays.find(ownerId, subjectId)
                    .map(record -> new ReportedResult.AssessmentEssay(record, graded(record.gradedItemJson())));
            case PLACEMENT_SPEAKING -> placementSpeaking.findOwned(subjectId, ownerId)
                    .map(stored -> new ReportedResult.PlacementSpeaking(subjectId, stored.status(), shown(stored.result()),
                            stored.completedAt()));
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> shown(String stored) {
        if (stored == null) return null;
        try {
            return json.readValue(stored, Map.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Không đọc được kết quả chấm đã lưu.", exception);
        }
    }

    private TestEssayGrade graded(String stored) {
        if (stored == null) return null;
        try {
            return json.readValue(stored, TestEssayGrade.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Không đọc được kết quả chấm đã lưu.", exception);
        }
    }
}
