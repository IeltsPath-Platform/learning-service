package com.ieltspath.learning.application.shared.port;

import com.ieltspath.learning.application.shared.port.LearningContentClient.SuggestionCandidates;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** How knowledge points relate to each other and to what a learner can study next. */
public interface KnowledgeContent {
    /** The active prerequisites of each knowledge point; a point without any maps to an empty list. */
    Map<UUID, List<UUID>> prerequisites(List<UUID> knowledgePointIds);

    /** Published practice sets, practice tests and lessons for these points (at most 50), none above {@code maxBand}. */
    SuggestionCandidates suggestionCandidates(List<UUID> knowledgePointIds, BigDecimal maxBand);
}
