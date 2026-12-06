package com.ieltspath.learning.application.shared.port;

import com.ieltspath.learning.application.shared.port.LearningContentClient.ErrorType;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Rubric;

import java.util.List;

/** What Writing and Speaking graders need from Content: the rubric of a task and the error codes. */
public interface GradingContent {
    /** Active grading rubric for a writing task. */
    Rubric getActiveRubric(String task);

    /** Error codes currently accepted by Content. */
    List<ErrorType> activeErrorTypes();

    /** Approved codes that apply to {@code skill}; the grader asks for WRITING. Without a skill-aware client it is the full list. */
    default List<ErrorType> activeErrorTypes(String skill) {
        return activeErrorTypes();
    }
}
