package com.ieltspath.learning.application.curriculum.port;

import com.ieltspath.learning.domain.curriculum.entity.LearnerCourseUnlock;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.UUID;

/** Commits unlock intents independently from the transaction that calls Access. */
public interface PendingCourseUnlockWriter {
    LearnerCourseUnlock createPending(UUID userId, UUID courseId, LearningSkill skill, int cost, UUID requestId);
    void cancel(UUID requestId);
}
