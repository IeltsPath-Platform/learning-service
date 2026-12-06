package com.ieltspath.learning.api.mastery.dto.response;

import com.ieltspath.learning.application.mastery.result.MasteryResult;
import java.util.UUID;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

public record MasteryResponse(UUID knowledgePointId, UUID topicId, double mastery, long evidenceCount,
                              LearningSkill skill) {
    public static MasteryResponse from(MasteryResult result) {
        return new MasteryResponse(result.knowledgePointId(), result.topicId(), result.mastery(),
                result.evidenceCount(), result.skill());
    }
}
