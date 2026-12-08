package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.application.shared.service.NameUuid;
import com.ieltspath.learning.domain.writing.repository.WritingCountedPromptRepository;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

/**
 * The one rule for which writing counts toward mastery: only the first successfully graded essay of a learner on a
 * prompt (a question, whatever its version) writes evidence. Every later essay on the same prompt (a revision, a new
 * essay, a retaken set or test, an examiner review of another essay) is graded and commented but writes none.
 *
 * <p>First means first to finish grading: whoever claims the prompt under the learner's lock holds it. Every caller
 * already holds that lock, so claims never race; the primary key of the table is the safety net. A prompt without a
 * question id (an essay stored before ids were kept) can neither be claimed nor held, so it never counts.
 */
@Component
public class WritingMasteryCounting {
    private static final UUID ASSESSMENT_PROMPT_NAMESPACE =
            NameUuid.v5(NameUuid.DNS_NAMESPACE, "ielts-path:assessment_writing_prompt");

    private final WritingCountedPromptRepository counted;
    private final Clock clock = Clock.systemUTC();

    public WritingMasteryCounting(WritingCountedPromptRepository counted) {
        this.counted = counted;
    }

    /**
     * The reference an Assessment essay holds a prompt under: one per test attempt and question, stable across the
     * result versions of a regrade, and computable from either side of an accepted report.
     */
    public static UUID assessmentRef(UUID attemptId, UUID questionVersionId) {
        return NameUuid.v5(ASSESSMENT_PROMPT_NAMESPACE, attemptId + ":" + questionVersionId);
    }

    /**
     * Takes the prompt for {@code submissionRef} when no essay counts for it yet. True when this essay now holds the
     * prompt, including when it already did (a regrade or a repeat); false when another essay holds it.
     */
    public boolean claim(UUID userId, UUID questionId, CountedPrompt.Source source, UUID submissionRef) {
        if (questionId == null) return false;
        return counted.claim(userId, questionId, source, submissionRef, clock.instant());
    }

    /** The essay that counts for the prompt; empty when none does, or when the prompt has no question id. */
    public Optional<CountedPrompt> countedOf(UUID userId, UUID questionId) {
        return questionId == null ? Optional.empty() : counted.find(userId, questionId);
    }

    /** Frees the prompt held by {@code submissionRef}, so a later essay can count; true when it held one. */
    public boolean release(UUID userId, UUID submissionRef) {
        return counted.release(userId, submissionRef);
    }
}
