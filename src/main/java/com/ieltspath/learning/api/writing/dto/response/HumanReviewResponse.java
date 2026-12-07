package com.ieltspath.learning.api.writing.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * The examiner's review as the learner reads it: the review fields as Assessment returns them, plus the study points the review
 * produced once it was applied to mastery ({@code []} before that). {@code checklist} is the examiner's PASS or FAIL for each
 * item of a short writing answer, which has no band and no criteria; it is left out for every other review.
 */
public record HumanReviewResponse(UUID reviewSubmissionId, String status, BigDecimal band,
                                  List<HumanReviewClient.Criterion> criteria, List<String> errorCodes, String feedback,
                                  List<HumanReviewClient.Annotation> annotations, UUID examinerId,
                                  List<JsonNode> studyPoints,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) List<HumanReviewClient.ChecklistMark> checklist) {
    public static HumanReviewResponse of(HumanReviewClient.Review review, List<JsonNode> studyPoints) {
        return new HumanReviewResponse(review.reviewSubmissionId(), review.status(), review.band(), review.criteria(),
                review.errorCodes(), review.feedback(), review.annotations(), review.examinerId(), studyPoints,
                review.checklist());
    }
}
