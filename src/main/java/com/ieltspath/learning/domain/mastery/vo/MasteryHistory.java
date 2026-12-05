package com.ieltspath.learning.domain.mastery.vo;

import java.util.List;
import java.util.UUID;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

/** A catalog knowledge point with the learner's last five outcomes (oldest first) and total evidence count. */
public record MasteryHistory(UUID knowledgePointId, UUID topicId, boolean hasPracticeSet, List<Boolean> correctness,
                             long evidenceCount, LearningSkill skill) {
    public MasteryHistory(UUID knowledgePointId, UUID topicId, boolean hasPracticeSet, List<Boolean> correctness,
                          long evidenceCount) {
        this(knowledgePointId, topicId, hasPracticeSet, correctness, evidenceCount, null);
    }
    public MasteryHistory {
        correctness = List.copyOf(correctness);
    }
}
