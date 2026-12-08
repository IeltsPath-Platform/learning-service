package com.ieltspath.learning.domain.writing.repository;

import com.ieltspath.learning.domain.writing.vo.CountedPrompt;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The writing prompts whose first successful grading already counts toward a learner's mastery: at most one essay per
 * learner and prompt. Written under the learner's lock; the primary key is the safety net behind it.
 */
public interface WritingCountedPromptRepository {
    /**
     * Makes {@code submissionRef} the essay that counts for the prompt when none does. Returns true when it now holds
     * the prompt (it was free, or it already held it), false when another essay holds it.
     */
    boolean claim(UUID userId, UUID questionId, CountedPrompt.Source source, UUID submissionRef, Instant countedAt);

    /** The essay that counts for the prompt; empty when none does yet. */
    Optional<CountedPrompt> find(UUID userId, UUID questionId);

    /** Frees every prompt that {@code submissionRef} holds; returns true when it held one. */
    boolean release(UUID userId, UUID submissionRef);
}
