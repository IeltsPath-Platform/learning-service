package com.ieltspath.learning.api.writing.dto.response;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The learner reads each checklist mark with the wording of its item; other reviews carry no checklist. */
class HumanReviewResponseTest {
    private final ObjectMapper json = new ObjectMapper();

    private static HumanReviewClient.Review review(List<HumanReviewClient.ChecklistMark> checklist) {
        return new HumanReviewClient.Review(UUID.randomUUID(), "DONE", null, null, List.of("LINKER_MISUSE"), "Well done.",
                List.of(), UUID.randomUUID(), null, checklist);
    }

    @Test
    void eachMarkCarriesTheWordingOfItsItemAndNullWhenThePromptHasNoSuchCode() {
        var response = HumanReviewResponse.of(review(List.of(new HumanReviewClient.ChecklistMark("OV_TREND", "PASS"),
                        new HumanReviewClient.ChecklistMark("GONE", "FAIL"))), List.of(),
                Map.of("OV_TREND", "States the overall trend"), Set.of("GONE"));

        assertEquals(List.of(new HumanReviewResponse.ChecklistResult("OV_TREND", "PASS", "States the overall trend", true),
                new HumanReviewResponse.ChecklistResult("GONE", "FAIL", null, false)), response.checklist());
    }

    @Test
    void theChecklistIsSerialisedWithCodeJudgmentAndCriterion() throws Exception {
        var response = HumanReviewResponse.of(review(List.of(new HumanReviewClient.ChecklistMark("OV_TREND", "PASS"))),
                List.of(), Map.of("OV_TREND", "States the overall trend"), Set.of());

        JsonNode item = json.valueToTree(response).get("checklist").get(0);

        assertEquals("OV_TREND", item.get("code").asText());
        assertEquals("PASS", item.get("judgment").asText());
        assertEquals("States the overall trend", item.get("criterion").asText());
    }

    @Test
    void aReviewWithoutAChecklistLeavesTheFieldOut() {
        var response = HumanReviewResponse.of(review(null), List.of(), Map.of("OV_TREND", "States the overall trend"),
                Set.of());

        assertNull(response.checklist());
        JsonNode tree = json.valueToTree(response);
        assertFalse(tree.has("checklist"));
        assertFalse(tree.has("taskPoints"));
        assertTrue(tree.has("studyPoints"));
    }

    @Test
    void longQuestionJudgmentsKeepTheWordingSuppliedByAssessment() {
        var marks = List.of(new HumanReviewClient.TaskPointMark(UUID.randomUUID().toString(), "FAIL", "Frozen wording"));
        var review = new HumanReviewClient.Review(UUID.randomUUID(), "DONE", new java.math.BigDecimal("6.5"),
                List.of(), List.of(), "Feedback", List.of(), UUID.randomUUID(), null, null, false, marks);
        var response = HumanReviewResponse.of(review, List.of(), Map.of(), Set.of());
        assertEquals(marks, response.taskPoints());
        assertEquals("Frozen wording", json.valueToTree(response).path("taskPoints").get(0).path("criterion").asText());
        assertNull(response.checklist());
    }
}
