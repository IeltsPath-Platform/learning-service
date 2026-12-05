package com.ieltspath.learning.domain.review.vo;

import java.util.Objects;
import java.util.UUID;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

/**
 * A review the learner has not finished. Only a {@code blocking} one holds back lessons, Practice and topic tests; an
 * optional one (picked from the review basket, or from a free practice test) never does.
 */
public record PendingReview(UUID reviewId, UUID lessonId, UUID knowledgePointId, LearningSkill skill,
                            boolean blocking, String triggerKind, boolean unblocked) {
    public PendingReview(UUID reviewId, UUID lessonId, UUID knowledgePointId, LearningSkill skill,
                         boolean blocking, String triggerKind) {
        this(reviewId, lessonId, knowledgePointId, skill, blocking, triggerKind, false);
    }
    public PendingReview(UUID reviewId, UUID lessonId, UUID knowledgePointId, LearningSkill skill, boolean blocking) {
        this(reviewId, lessonId, knowledgePointId, skill, blocking, null, false);
    }
    public PendingReview(UUID reviewId, UUID lessonId, UUID knowledgePointId, LearningSkill skill) {
        this(reviewId, lessonId, knowledgePointId, skill, true, null, false);
    }
    public PendingReview(UUID reviewId, UUID lessonId, UUID knowledgePointId) {
        this(reviewId, lessonId, knowledgePointId, null, true, null, false);
    }
    public PendingReview {
        Objects.requireNonNull(reviewId, "reviewId");
        Objects.requireNonNull(lessonId, "lessonId");
        Objects.requireNonNull(knowledgePointId, "knowledgePointId");
    }
}
