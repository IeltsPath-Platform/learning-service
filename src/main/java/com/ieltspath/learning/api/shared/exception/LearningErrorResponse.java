package com.ieltspath.learning.api.shared.exception;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record LearningErrorResponse(String detail, String code, List<Review> reviews, UUID submissionId,
                                    List<UUID> lessonIds, Instant nextHeartAt, Integer refillCost,
                                    Map<String, String> details) {
    /** Standard error text, alongside the detail field retained for existing clients. */
    @JsonProperty("message")
    public String message() { return detail; }

    public LearningErrorResponse(String detail, String code, List<Review> reviews, UUID submissionId,
                                 List<UUID> lessonIds, Instant nextHeartAt, Integer refillCost) {
        this(detail, code, reviews, submissionId, lessonIds, nextHeartAt, refillCost, null);
    }
    public LearningErrorResponse(String detail, String code, List<Review> reviews) {
        this(detail, code, reviews, null, null, null, null, null);
    }

    public LearningErrorResponse(String detail, String code, List<Review> reviews, UUID submissionId) {
        this(detail, code, reviews, submissionId, null, null, null, null);
    }

    public LearningErrorResponse(String detail, String code, List<Review> reviews, UUID submissionId,
                                 List<UUID> lessonIds) {
        this(detail, code, reviews, submissionId, lessonIds, null, null, null);
    }

    public record Review(UUID reviewId, UUID lessonId, UUID knowledgePointId,
                         @JsonInclude(JsonInclude.Include.NON_NULL) LearningSkill skill) {}
}
