package com.ieltspath.learning.application.staff.service;

import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository.StoredEvidence;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.service.WritingEvidenceRule;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;

/**
 * Takes back the mastery evidence one AI grading wrote, and nothing else. Evidence is stored under a reference hashed
 * from the answer that wrote it, so each kind of result recomputes the references of its own rows: a lesson essay, or the
 * essay of a Writing review's attempt, by its submission, a Practice answer by the attempt's submit request and its
 * question, an Assessment essay by the result
 * version and item. A free Writing or Speaking submission wrote no evidence. An essay that counted for its writing
 * prompt also gives the prompt back, so the learner's next essay on it counts. Runs inside the learner's lock; the
 * caller rebuilds the mastery profiles of the knowledge points returned.
 */
@Component
public class AiResultEvidenceDrop {
    private static final Set<EvidenceSource> LESSON_ESSAY_SOURCES = EnumSet.of(EvidenceSource.LESSON_WRITING);
    private static final Set<EvidenceSource> REVIEW_ESSAY_SOURCES = EnumSet.of(EvidenceSource.PRACTICE_SET);
    private static final Set<EvidenceSource> PRACTICE_ESSAY_SOURCES =
            EnumSet.of(EvidenceSource.PRACTICE_SET, EvidenceSource.ERROR_TRAP);
    private static final Set<EvidenceSource> PRACTICE_SPEAKING_SOURCES =
            EnumSet.of(EvidenceSource.LESSON_SPEAKING, EvidenceSource.ERROR_TRAP);
    private static final Set<EvidenceSource> ASSESSMENT_SOURCES = EnumSet.of(EvidenceSource.ASSESSMENT);

    private final KnowledgeEvidenceRepository evidence;
    private final PracticeAttemptRepository attempts;
    private final SpeakingSubmissionRepository speaking;
    private final AssessmentEssayLookup assessmentEssays;
    private final WritingMasteryCounting counting;
    private final WritingEvidenceRule writingEvidence = new WritingEvidenceRule();

    public AiResultEvidenceDrop(KnowledgeEvidenceRepository evidence, PracticeAttemptRepository attempts,
                                SpeakingSubmissionRepository speaking, AssessmentEssayLookup assessmentEssays,
                                WritingMasteryCounting counting) {
        this.counting = counting;
        this.evidence = evidence;
        this.attempts = attempts;
        this.speaking = speaking;
        this.assessmentEssays = assessmentEssays;
    }

    /** @return the knowledge points that lost evidence; empty when the result wrote none */
    public Set<UUID> drop(UUID userId, ReportedResult reported) {
        return switch (reported) {
            case ReportedResult.Writing writing -> ofEssay(userId, writing.submission());
            case ReportedResult.Speaking spoken -> ofSpeaking(userId, spoken.submission());
            case ReportedResult.AssessmentEssay essay -> ofAssessmentEssay(userId, essay.record());
            // The placement test writes no learning evidence.
            case ReportedResult.PlacementSpeaking ignored -> Set.of();
        };
    }

    private Set<UUID> ofEssay(UUID userId, WritingSubmission essay) {
        if (essay.isFree()) return Set.of();
        // The essay no longer counts for its prompt, so a later essay on it can.
        counting.release(userId, essay.id());
        if (essay.practiceAttemptId() == null) {
            // A lesson essay or revision wrote one row per knowledge point its grade decided, keyed by the submission.
            return removeKeyedByEssay(userId, essay, LESSON_ESSAY_SOURCES);
        }
        boolean reviewAttempt = attempts.findOwned(userId, essay.practiceAttemptId())
                .map(attempt -> attempt.origin() == PracticeOrigin.FREE).orElse(false);
        // The attempt of a Writing review is never submitted as a set, so its first essay's evidence is keyed by the essay.
        if (reviewAttempt) return removeKeyedByEssay(userId, essay, REVIEW_ESSAY_SOURCES);
        UUID question = essay.prompt().questionVersionId();
        return ofPracticeAnswers(userId, essay.practiceAttemptId(), List.of(question), PRACTICE_ESSAY_SOURCES);
    }

    private Set<UUID> removeKeyedByEssay(UUID userId, WritingSubmission essay, Set<EvidenceSource> sources) {
        List<UUID> questionPoints = essay.prompt().knowledgePointIds() == null ? List.of()
                : List.copyOf(new java.util.LinkedHashSet<>(essay.prompt().knowledgePointIds()));
        Set<UUID> points = writingEvidence.derive(questionPoints, essay.prompt().passBand(),
                Boolean.TRUE.equals(essay.passed()), essay.grade()).correctByKnowledgePoint().keySet();
        List<UUID> references = points.stream()
                .map(point -> LessonEvidenceReference.forWriting(essay.id(), point)).toList();
        return evidence.removeBySourceReferences(userId, sources, references);
    }

    private Set<UUID> ofSpeaking(UUID userId, SpeakingSubmission recorded) {
        if (recorded.practiceAttemptId() == null) return Set.of();
        // The attempt took its evidence from the newest submission only; an older one wrote none.
        boolean newest = speaking.findLatestForAttempt(userId, recorded.practiceAttemptId())
                .map(latest -> latest.id().equals(recorded.id())).orElse(false);
        if (!newest) return Set.of();
        List<UUID> questions = recorded.recordings().stream().map(recording -> recording.questionVersionId()).toList();
        return ofPracticeAnswers(userId, recorded.practiceAttemptId(), questions, PRACTICE_SPEAKING_SOURCES);
    }

    /**
     * Practice evidence is keyed by the request that submitted the attempt. Only rows of the given questions whose
     * reference matches that request are taken, so another attempt's evidence for the same point stays.
     */
    private Set<UUID> ofPracticeAnswers(UUID userId, UUID attemptId, Collection<UUID> questions,
                                        Set<EvidenceSource> sources) {
        UUID submitRequest = attempts.findOwned(userId, attemptId).map(PracticeAttempt::requestId).orElse(null);
        if (submitRequest == null) return Set.of();
        return removeMatching(userId, questions, sources, (question, point) ->
                LessonEvidenceReference.forPracticeSet(submitRequest, question, point));
    }

    private Set<UUID> removeMatching(UUID userId, Collection<UUID> questions, Set<EvidenceSource> sources,
                                     BiFunction<UUID, UUID, UUID> expectedReference) {
        List<UUID> references = new ArrayList<>();
        for (StoredEvidence row : evidence.findByQuestionVersions(userId, questions, sources)) {
            UUID expected = expectedReference.apply(row.questionVersionId(), row.knowledgePointId());
            if (expected.equals(row.sourceReferenceId())) references.add(row.sourceReferenceId());
        }
        return evidence.removeBySourceReferences(userId, sources, references);
    }

    private Set<UUID> ofAssessmentEssay(UUID userId, AssessmentEssayLookup.EssayRecord essay) {
        counting.release(userId, WritingMasteryCounting.assessmentRef(essay.attemptId(), essay.questionVersionId()));
        // The result version and item that applied the essay's test result name its evidence rows. A result applied
        // before Learning kept the result id cannot be told apart from the other items of its test.
        return assessmentEssays.findEvidenceKey(userId, essay.attemptId(), essay.questionVersionId())
                .filter(key -> key.resultId() != null)
                .map(key -> evidence.removeBySourceReferences(userId, ASSESSMENT_SOURCES,
                        key.knowledgePointIds().stream().map(point -> LessonEvidenceReference.forAssessment(
                                key.resultId(), key.resultVersion(), key.itemResultId(), point)).toList()))
                .orElse(Set.of());
    }
}
