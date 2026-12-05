package com.ieltspath.learning.api.review.dto.response;

import com.ieltspath.learning.domain.review.vo.ReviewListEntry;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.time.Instant;
import java.util.UUID;

public record ReviewListResponse(UUID reviewId, UUID knowledgePointId, UUID lessonId,
                                 LearningSkill skill, String stage, Instant createdAt,
                                 UUID sourcePackageId, boolean blocking) {
    public static ReviewListResponse from(ReviewListEntry entry) {
        return new ReviewListResponse(entry.reviewId(), entry.knowledgePointId(), entry.lessonId(),
                entry.skill(), entry.stage().name(), entry.createdAt(), entry.sourcePackageId(), entry.blocking());
    }
}
