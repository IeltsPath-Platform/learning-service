package com.ieltspath.learning.api.writing.dto.response;

import java.util.Set;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The examiner's review as the learner reads it: the review fields as Assessment returns them, plus the study points the review
 * produced once it was applied to mastery ({@code []} before that). {@code checklist} is the examiner's PASS or FAIL for each
 * item of a short writing answer, which has no band and no criteria, with the wording of the item taken from the prompt kept with
 * the essay; it is left out for every other review.
 */
public record HumanReviewResponse(UUID reviewSubmissionId, String status, BigDecimal band,
                                  List<HumanReviewClient.Criterion> criteria, List<String> errorCodes, String feedback,
                                  List<HumanReviewClient.Annotation> annotations, UUID examinerId,
                                  List<JsonNode> studyPoints,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) List<ChecklistResult> checklist,
                                  boolean systemSent,
                                  @JsonInclude(JsonInclude.Include.NON_NULL) List<HumanReviewClient.TaskPointMark> taskPoints) {
    /**
     * @param criterion what the item asked of the answer; null when the stored prompt has no item with this code
     * @param required  false for an item that does not decide whether the answer passes
     */
    public record ChecklistResult(String code, String judgment, String criterion, boolean required) {}

    /** {@code criteria} maps a checklist item code to its wording; a code it does not hold gets a null {@code criterion}. */
    public static HumanReviewResponse of(HumanReviewClient.Review review, List<JsonNode> studyPoints,
                                         Map<String, String> criteria, Set<String> optionalCodes) {
        List<ChecklistResult> checklist = review.checklist() == null ? null : review.checklist().stream()
                .map(mark -> new ChecklistResult(mark.code(), mark.judgment(), criteria.get(mark.code()),
                        !optionalCodes.contains(mark.code()))).toList();
        return new HumanReviewResponse(review.reviewSubmissionId(), review.status(), review.band(), review.criteria(),
                review.errorCodes(), review.feedback(), review.annotations(), review.examinerId(), studyPoints, checklist,
                review.systemSent(), review.taskPoints());
    }
}
