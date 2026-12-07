package com.ieltspath.learning.domain.writing.vo;

import java.time.Instant;
import java.util.UUID;

/**
 * The essay whose grading already counts toward a learner's mastery for one writing prompt. {@code submissionRef}
 * identifies that essay (see {@link Source}); a prompt has at most one per learner.
 */
public record CountedPrompt(UUID questionId, Source source, UUID submissionRef, Instant countedAt) {
    /**
     * Where the counted essay came from. {@code submissionRef} is the writing submission id for {@code LESSON} and
     * {@code PRACTICE}; for {@code ASSESSMENT} it is a reference derived from the test attempt and the question.
     */
    public enum Source { LESSON, PRACTICE, ASSESSMENT }
}
