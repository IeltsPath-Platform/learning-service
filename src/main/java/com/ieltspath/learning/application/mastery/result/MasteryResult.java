package com.ieltspath.learning.application.mastery.result;

import java.util.UUID;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

public record MasteryResult(UUID knowledgePointId, UUID topicId, double mastery, long evidenceCount,
                            LearningSkill skill) {
    public MasteryResult(UUID knowledgePointId, UUID topicId, double mastery, long evidenceCount) {
        this(knowledgePointId, topicId, mastery, evidenceCount, null);
    }
}
