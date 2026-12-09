package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.writing.command.HumanReviewResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HumanReviewCompletedParserTest {
    private final HumanReviewCompletedParser parser = new HumanReviewCompletedParser(new ObjectMapper());

    private static final String VALID = """
            {"eventId":"30000000-0000-4000-8000-000000000001",
             "eventType":"assessment.human-review-completed.v1",
             "occurredAt":"2026-11-05T10:00:00Z",
             "learnerId":"30000000-0000-4000-8000-000000000002",
             "reviewSubmissionId":"30000000-0000-4000-8000-000000000003",
             "sourceSubmissionId":"30000000-0000-4000-8000-000000000004",
             "criteria":[{"criterion":"coherence","band":5.0}],
             "errorCodes":[{"code":"LINKER_MISUSE","count":2}]}
            """;

    @Test
    void readsTheContractIntoTheResult() {
        HumanReviewResult result = parser.parse(VALID.getBytes(StandardCharsets.UTF_8));

        assertEquals("30000000-0000-4000-8000-000000000002", result.learnerId().toString());
        assertEquals("30000000-0000-4000-8000-000000000004", result.sourceSubmissionId().toString());
        assertEquals(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))), result.criteria());
        assertEquals(List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 2)), result.errorCodes());
    }

    private static final String SHORT_REVIEW = """
            {"eventId":"30000000-0000-4000-8000-000000000001",
             "eventType":"assessment.human-review-completed.v1",
             "occurredAt":"2026-11-05T10:00:00Z",
             "learnerId":"30000000-0000-4000-8000-000000000002",
             "reviewSubmissionId":"30000000-0000-4000-8000-000000000003",
             "sourceSubmissionId":"30000000-0000-4000-8000-000000000004",
             "criteria":[],
             "errorCodes":[{"code":"LINKER_MISUSE","count":1}],
             "checklist":[{"code":"OV_TREND","judgment":"PASS"},{"code":"DATA_FIG","judgment":"FAIL"}]}
            """;

    @Test
    void aReviewWithoutAChecklistHasNoneAndOneWithAChecklistKeepsItsOrder() {
        assertNull(parser.parse(VALID.getBytes(StandardCharsets.UTF_8)).checklist());
        assertNull(parser.parse(VALID.replace("\"errorCodes\"", "\"checklist\":null,\"errorCodes\"")
                .getBytes(StandardCharsets.UTF_8)).checklist());

        HumanReviewResult result = parser.parse(SHORT_REVIEW.getBytes(StandardCharsets.UTF_8));

        assertEquals(List.of(new HumanReviewResult.ChecklistMark("OV_TREND", "PASS"),
                new HumanReviewResult.ChecklistMark("DATA_FIG", "FAIL")), result.checklist());
        assertEquals(List.of(), result.criteria());
        assertEquals(List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 1)), result.errorCodes());
    }

    @Test
    void refusesAChecklistThatIsEmptyRepeatedOrJudgedNeitherPassNorFail() {
        for (String checklist : List.of(
                "[]", "{}", "[{\"code\":\"A\",\"judgment\":\"MAYBE\"}]", "[{\"code\":\"A\",\"judgment\":\"pass\"}]",
                "[{\"code\":\"A\",\"judgment\":\"PASS\"},{\"code\":\"A\",\"judgment\":\"FAIL\"}]",
                "[{\"judgment\":\"PASS\"}]", "[{\"code\":\"A\"}]", "[\"A\"]")) {
            String body = SHORT_REVIEW.replaceAll("\"checklist\":\\[.*\\]\\}", "\"checklist\":" + checklist + "}");
            assertThrows(IllegalArgumentException.class, () -> parser.parse(body.getBytes(StandardCharsets.UTF_8)), checklist);
        }
    }

    @Test
    void refusesAnotherEventTypeOrAMalformedBody() {
        assertThrows(IllegalArgumentException.class, () -> parser.parse("not json".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> parser.parse(
                VALID.replace("assessment.human-review-completed.v1", "assessment.grading-completed.v1")
                        .getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void refusesAMarkCountBelowOne() {
        assertThrows(IllegalArgumentException.class, () -> parser.parse(
                VALID.replace("\"count\":2", "\"count\":0").getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void refusesAnIdThatIsNotAUuid() {
        assertThrows(IllegalArgumentException.class, () -> parser.parse(
                VALID.replace("30000000-0000-4000-8000-000000000002", "not-a-uuid").getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void readsOptionalTaskPointsAndRejectsMalformedOrAmbiguousJudgments() throws Exception {
        var json = new ObjectMapper();
        var root = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(VALID);
        assertNull(parser.parse(json.writeValueAsBytes(root)).taskPoints());
        String code = "00000000-0000-0000-0000-000000000001";
        root.set("taskPoints", json.readTree("[{\"code\":\"" + code + "\",\"judgment\":\"FAIL\"}]"));
        assertEquals(List.of(new HumanReviewResult.ChecklistMark(code, "FAIL")),
                parser.parse(json.writeValueAsBytes(root)).taskPoints());
        for (String invalid : List.of("[]", "{}", "[null]",
                "[{\"code\":\"1-1-1-1-1\",\"judgment\":\"PASS\"}]",
                "[{\"code\":\"" + code + "\",\"judgment\":\"MAYBE\"}]",
                "[{\"code\":\"" + code + "\",\"judgment\":\"PASS\"},{\"code\":\"" + code + "\",\"judgment\":\"FAIL\"}]")) {
            root.set("taskPoints", json.readTree(invalid));
            assertThrows(IllegalArgumentException.class, () -> parser.parse(json.writeValueAsBytes(root)), invalid);
        }
        var points = root.putArray("taskPoints");
        for (int i = 0; i < 5; i++) points.addObject().put("code", java.util.UUID.randomUUID().toString()).put("judgment", "PASS");
        assertThrows(IllegalArgumentException.class, () -> parser.parse(json.writeValueAsBytes(root)));
        points.remove(4);
        root.set("checklist", json.readTree("[{\"code\":\"A\",\"judgment\":\"PASS\"}]"));
        assertThrows(IllegalArgumentException.class, () -> parser.parse(json.writeValueAsBytes(root)));
    }
}
