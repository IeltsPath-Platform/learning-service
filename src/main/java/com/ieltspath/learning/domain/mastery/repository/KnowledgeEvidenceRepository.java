package com.ieltspath.learning.domain.mastery.repository;

import com.ieltspath.learning.domain.mastery.vo.EvidencePoint;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.MasteryHistory;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Mastery evidence in arrival order; a row already stored for the same source reference is kept. */
public interface KnowledgeEvidenceRepository {
    void append(UUID userId, List<KnowledgeEvidence> evidence);

    /**
     * Removes the formal-result evidence of a regraded attempt; lesson, review and writing evidence stay.
     *
     * @return the knowledge points that lost evidence, so their profiles can be rebuilt
     */
    Set<UUID> removeAssessmentEvidence(UUID userId, UUID attemptId);

    /** Every catalog knowledge point with the learner's history, including points without evidence. */
    List<MasteryHistory> findMasteryHistories(UUID userId);

    /** The same history for only the given catalog knowledge points. */
    List<MasteryHistory> findMasteryHistories(UUID userId, Collection<UUID> knowledgePointIds);

    /**
     * The newest {@code perPoint} evidence rows of each given point, oldest first, for the MP-1.0 formula. Points
     * without evidence are absent.
     */
    Map<UUID, List<EvidencePoint>> findEvidencePoints(UUID userId, Collection<UUID> knowledgePointIds, int perPoint);

    /**
     * Removes one learner's AI-graded writing evidence (lesson and practice essays) with the given source references, so an
     * examiner's result can replace it. Other sources are never touched, even when a reference matches.
     *
     * @return the knowledge points that lost evidence, so their profiles can be rebuilt
     */
    Set<UUID> removeWritingEvidence(UUID userId, Collection<UUID> sourceReferenceIds);

    /** When each of the given knowledge points last received evidence; points without evidence are absent. */
    Map<UUID, Instant> lastEvidenceAt(UUID userId, Collection<UUID> knowledgePointIds);

    /** An evidence row with what is needed to tell which answer wrote it. */
    record StoredEvidence(UUID knowledgePointId, EvidenceSource source, UUID sourceReferenceId,
                          UUID questionVersionId) {}

    /**
     * The learner's evidence of the given sources that was written for one of the question versions. Only rows that
     * carry their question version (Practice and Speaking Practice answers) are found.
     */
    List<StoredEvidence> findByQuestionVersions(UUID userId, Collection<UUID> questionVersionIds,
                                                Collection<EvidenceSource> sources);

    /**
     * Removes the learner's evidence of the given sources whose source reference is one of {@code sourceReferenceIds},
     * so an answer's evidence can be taken back without touching any other row, even one for the same knowledge point.
     *
     * @return the knowledge points that lost evidence, so their profiles can be rebuilt
     */
    Set<UUID> removeBySourceReferences(UUID userId, Collection<EvidenceSource> sources,
                                       Collection<UUID> sourceReferenceIds);
}
