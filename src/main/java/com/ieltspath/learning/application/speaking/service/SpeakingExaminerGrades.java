package com.ieltspath.learning.application.speaking.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingExaminerOutcomeRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

/**
 * Reads the grade an examiner gave a Speaking answer of a lesson's practice attempt, so the attempt can count it as it counts
 * an AI grade. The answer waits for its examiner in {@code AWAITING_EXAMINER}; once Learning has applied the examiner's grade,
 * this gives the same answer as a graded one (in memory only, never stored).
 */
@Component
public class SpeakingExaminerGrades {
    private static final TypeReference<Map<String, Object>> SIGNALS = new TypeReference<>() { };

    private final SpeakingExaminerOutcomeRepository outcomes;
    private final ObjectMapper json;

    public SpeakingExaminerGrades(SpeakingExaminerOutcomeRepository outcomes, ObjectMapper json) {
        this.outcomes = outcomes;
        this.json = json;
    }

    /** The answer as graded by its examiner; empty when it is not waiting for an examiner or the examiner has not graded it. */
    public Optional<SpeakingSubmission> gradedView(SpeakingSubmission answer) {
        if (!answer.isForExaminer() || answer.status() != SpeakingSubmissionStatus.AWAITING_EXAMINER) return Optional.empty();
        return outcomes.find(answer.id()).map(outcome -> answer.asGradedByExaminer(
                Map.of("signals", signals(outcome.signalsJson())), outcome.overallBand()));
    }

    /** Whether the examiner has graded the answer (its grade was applied). */
    public boolean isGraded(java.util.UUID submissionId) {
        return outcomes.find(submissionId).isPresent();
    }

    private Map<String, Object> signals(String stored) {
        try {
            return json.readValue(stored, SIGNALS);
        } catch (JsonProcessingException unreadable) {
            throw new IllegalStateException("the stored examiner grade is not readable", unreadable);
        }
    }
}
