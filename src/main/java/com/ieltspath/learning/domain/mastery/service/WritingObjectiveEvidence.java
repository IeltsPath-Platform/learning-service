package com.ieltspath.learning.domain.mastery.service;

import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Objective Writing answers contribute mastery outside lesson exercise blocks. They never raise ordinary weak-point
 * reviews. Error-trap points are exempt from both restrictions; a point the catalog does not know is kept.
 */
public final class WritingObjectiveEvidence {
    private WritingObjectiveEvidence() {}

    /** True when an objective answer must not raise an ordinary review, regardless of its evidence source. */
    public static boolean excludesOrdinaryReview(UUID knowledgePointId, Map<UUID, LearningSkill> skillByKp, Set<UUID> trapKps) {
        return skillByKp.get(knowledgePointId) == LearningSkill.WRITING && !trapKps.contains(knowledgePointId);
    }

    /** The evidence of {@code objective} answers that still counts, in the order given. */
    public static List<KnowledgeEvidence> keep(List<KnowledgeEvidence> objective, Map<UUID, LearningSkill> skillByKp,
                                               Set<UUID> trapKps) {
        List<KnowledgeEvidence> kept = new ArrayList<>(objective.size());
        for (KnowledgeEvidence row : objective) {
            if (row.source() != EvidenceSource.LESSON_EXERCISE
                    || !excludesOrdinaryReview(row.knowledgePointId(), skillByKp, trapKps)) kept.add(row);
        }
        return kept;
    }
}
