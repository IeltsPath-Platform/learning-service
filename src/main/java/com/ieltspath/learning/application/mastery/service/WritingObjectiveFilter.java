package com.ieltspath.learning.application.mastery.service;

import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.service.WritingObjectiveEvidence;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Applies {@link WritingObjectiveEvidence} to the objective answers of a submission, from the skills held in the local
 * knowledge-point catalog. It reads the catalog once per scope and never asks Content, so it is safe inside the learner's
 * transaction.
 */
@Component
public class WritingObjectiveFilter {
    private final KnowledgePointCatalogRepository catalog;

    public WritingObjectiveFilter(KnowledgePointCatalogRepository catalog) {
        this.catalog = catalog;
    }

    /** What the catalog says about {@code knowledgePointIds}, read once; use it for every answer of one submission. */
    public Scope scope(Collection<UUID> knowledgePointIds) {
        Set<UUID> ids = new LinkedHashSet<>(knowledgePointIds);
        if (ids.isEmpty()) return Scope.NONE;
        Map<UUID, LearningSkill> skillByKp = new HashMap<>();
        Set<UUID> trapKps = new HashSet<>();
        for (KnowledgePointCatalogEntry entry : catalog.findByIds(ids)) {
            if (entry.skill() != null) skillByKp.put(entry.knowledgePointId(), entry.skill());
            // A point with a parent is an error-trap child.
            if (entry.parentKnowledgePointId() != null) trapKps.add(entry.knowledgePointId());
        }
        return new Scope(skillByKp, trapKps);
    }

    /** The evidence of {@code objective} answers that still counts; reads the catalog for the points they name. */
    public List<KnowledgeEvidence> keep(List<KnowledgeEvidence> objective) {
        if (objective.isEmpty()) return objective;
        return scope(objective.stream().map(KnowledgeEvidence::knowledgePointId).toList()).keep(objective);
    }

    /** The skill and error-trap facts of a set of points, already read. */
    public record Scope(Map<UUID, LearningSkill> skillByKp, Set<UUID> trapKps) {
        static final Scope NONE = new Scope(Map.of(), Set.of());

        public List<KnowledgeEvidence> keep(List<KnowledgeEvidence> objective) {
            return WritingObjectiveEvidence.keep(objective, skillByKp, trapKps);
        }

        /** Objective Writing answers count outside lessons but never raise ordinary reviews. */
        public boolean excludesOrdinaryReview(UUID knowledgePointId) {
            return WritingObjectiveEvidence.excludesOrdinaryReview(knowledgePointId, skillByKp, trapKps);
        }

        /** The points of {@code knowledgePointIds} that may still lead to an ordinary weak-point review. */
        public Set<UUID> reviewable(Collection<UUID> knowledgePointIds) {
            Set<UUID> reviewable = new LinkedHashSet<>();
            for (UUID id : knowledgePointIds) {
                if (!excludesOrdinaryReview(id)) reviewable.add(id);
            }
            return reviewable;
        }
    }
}
