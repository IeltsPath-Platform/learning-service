package com.ieltspath.learning.application.speaking.service;

import com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePoint;

import java.util.List;

/**
 * What the grading job needs from Content besides the rubric: the Speaking error types the grader may name and the
 * knowledge points it may refer to. The job has no learner token and cannot call Content, so the learner's own request
 * captures this when the submission is completed (see {@link SpeakingGradingContextCapture}).
 */
public record SpeakingGradingContext(List<ErrorOption> errorTypes,
                                     List<KnowledgePoint> knowledgePoints) {
    /** A Speaking error code the grader may use, with its name. */
    public record ErrorOption(String code, String name) { }

    public SpeakingGradingContext {
        errorTypes = errorTypes == null ? List.of() : List.copyOf(errorTypes);
        knowledgePoints = knowledgePoints == null ? List.of() : List.copyOf(knowledgePoints);
    }

    public static SpeakingGradingContext empty() {
        return new SpeakingGradingContext(List.of(), List.of());
    }
}
