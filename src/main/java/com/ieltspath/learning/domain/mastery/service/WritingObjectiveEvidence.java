package com.ieltspath.learning.domain.mastery.service;

import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Writing mastery comes from written work only. A multiple-choice or fill-in answer on a Writing knowledge point is
 * practice: it is still graded and logged, but it is not mastery evidence. Error-trap points are exempt, because the
 * error-pattern reviews are decided from their own mastery profile. A point the catalog does not know is kept.
 */
public final class WritingObjectiveEvidence {
    private WritingObjectiveEvidence() {}

    /** True when an objective answer on this point must not become mastery evidence. */
    public static boolean drops(UUID knowledgePointId, Map<UUID, LearningSkill> skillByKp, Set<UUID> trapKps) {
        return skillByKp.get(knowledgePointId) == LearningSkill.WRITING && !trapKps.contains(knowledgePointId);
    }

    /** The evidence of {@code objective} answers that still counts, in the order given. */
    public static List<KnowledgeEvidence> keep(List<KnowledgeEvidence> objective, Map<UUID, LearningSkill> skillByKp,
                                               Set<UUID> trapKps) {
        List<KnowledgeEvidence> kept = new ArrayList<>(objective.size());
        for (KnowledgeEvidence row : objective) {
            if (!drops(row.knowledgePointId(), skillByKp, trapKps)) kept.add(row);
        }
        return kept;
    }
}
