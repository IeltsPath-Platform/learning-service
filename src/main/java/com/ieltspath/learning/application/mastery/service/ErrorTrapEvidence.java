package com.ieltspath.learning.application.mastery.service;

import com.ieltspath.learning.application.mastery.result.ErrorTrapResult;
import com.ieltspath.learning.domain.mastery.service.TrapEvidenceRule;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.practice.vo.PracticeSubmission;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.ieltspath.learning.application.review.service.ErrorTrapReviews;
import com.ieltspath.learning.application.review.service.ErrorTypeTexts;
import com.ieltspath.learning.application.review.service.TrapReviewCompletion;

/** Adds trap evidence to a submission's normal evidence batch using only the local learning catalog. */
@Component
public class ErrorTrapEvidence {
    private final ErrorTrapCatalog traps;
    private final ErrorTrapReviews reviews;
    private final ErrorTypeTexts errorTypeTexts;

    @Autowired
    public ErrorTrapEvidence(ErrorTrapCatalog traps, ErrorTrapReviews reviews, ErrorTypeTexts errorTypeTexts) {
        this.traps = traps;
        this.reviews = reviews;
        this.errorTypeTexts = errorTypeTexts;
    }

    public ErrorTraps load() { return traps.load(); }
    public ErrorTraps loadIfNeeded(boolean hasDistractors) {
        return hasDistractors ? load() : null;
    }

    public void append(List<KnowledgeEvidence> evidence, Set<UUID> withoutMilestone, Map<String, Object> answerSpec,
                       boolean correct, String errorCode, UUID questionVersionId,
                       Function<UUID, UUID> referenceId, ErrorTraps catalog) {
        if (answerSpec == null || !(answerSpec.get("distractors") instanceof Map<?, ?>) || catalog == null) return;
        for (var outcome : TrapEvidenceRule.outcomes(answerSpec, correct, errorCode, catalog.trapKpByCode())) {
            evidence.add(KnowledgeEvidence.of(outcome.trapKnowledgePointId(), outcome.correct(), EvidenceSource.ERROR_TRAP,
                    referenceId.apply(outcome.trapKnowledgePointId())).forQuestion(questionVersionId));
            withoutMilestone.add(outcome.trapKnowledgePointId());
        }
    }

    /** Trigger parent reviews only after the caller has stored evidence and refreshed mastery. */
    public void createReviews(UUID userId, UUID submissionLessonId, List<KnowledgeEvidence> evidence) {
        createReviews(userId, submissionLessonId, evidence, null);
    }

    /** As above; {@code sourceAttemptId} is the Practice attempt the evidence comes from, null for any other source. */
    public void createReviews(UUID userId, UUID submissionLessonId, List<KnowledgeEvidence> evidence,
                              UUID sourceAttemptId) {
        if (evidence == null || evidence.isEmpty()) return;
        Set<UUID> trapKps = evidence.stream().filter(answer -> answer.source() == EvidenceSource.ERROR_TRAP)
                .map(KnowledgeEvidence::knowledgePointId).collect(Collectors.toSet());
        if (sourceAttemptId == null) reviews.create(userId, submissionLessonId, trapKps);
        else reviews.create(userId, submissionLessonId, trapKps, sourceAttemptId);
    }

    /**
     * The error-pattern reviews this evidence made due, from the learner's own data only. Create them after the submission
     * commits with {@link TrapReviewCompletion}, which asks Content with no transaction open.
     */
    public List<ErrorTrapReviews.DueTrap> dueReviews(UUID userId, List<KnowledgeEvidence> evidence) {
        if (evidence == null || evidence.isEmpty()) return List.of();
        Set<UUID> trapKps = evidence.stream().filter(answer -> answer.source() == EvidenceSource.ERROR_TRAP)
                .map(KnowledgeEvidence::knowledgePointId).collect(Collectors.toSet());
        return reviews.due(userId, trapKps);
    }

    /** Reads the labels now so that {@link #knownErrorTexts} can answer inside a transaction; call it before one opens. */
    public void warmErrorTexts() {
        errorTypeTexts.byCode();
    }

    /** The labels already read, with no call to Content; empty when no code needs one. */
    public Map<String, ErrorTypeTexts.Text> knownErrorTexts(Collection<String> errorCodes) {
        if (errorCodes == null || errorCodes.stream().noneMatch(java.util.Objects::nonNull)) return Map.of();
        return errorTypeTexts.known();
    }

    /** Resolves all learner-facing labels with one Content lookup for a submission. */
    public Map<String, ErrorTypeTexts.Text> errorTexts(Collection<String> errorCodes) {
        if (errorCodes == null || errorCodes.stream().noneMatch(java.util.Objects::nonNull)) {
            return Map.of();
        }
        return errorTypeTexts.byCode();
    }

    public ErrorTrapResult feedback(String code, Map<String, ErrorTypeTexts.Text> texts) {
        if (code == null || texts == null) return null;
        ErrorTypeTexts.Text text = texts.get(code);
        return text == null ? null : new ErrorTrapResult(code, text.name(), text.fixHint());
    }

    public PracticeSubmission.ErrorTrap practiceFeedback(String code, Map<String, ErrorTypeTexts.Text> texts) {
        if (code == null || texts == null) return null;
        ErrorTypeTexts.Text text = texts.get(code);
        return text == null ? null : new PracticeSubmission.ErrorTrap(code, text.name(), text.fixHint());
    }
}
