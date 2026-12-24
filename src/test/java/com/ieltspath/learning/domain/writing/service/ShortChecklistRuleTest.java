package com.ieltspath.learning.domain.writing.service;

import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import com.ieltspath.learning.domain.writing.vo.WritingGrade.ChecklistJudgment;
import com.ieltspath.learning.domain.writing.vo.WritingGrade.Judgment;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The grouping of judged checklist items by knowledge point. */
class ShortChecklistRuleTest {
    private static final UUID POINT_A = UUID.randomUUID();
    private static final UUID POINT_B = UUID.randomUUID();

    private final ShortChecklistRule rule = new ShortChecklistRule();

    private static ChecklistJudgment item(UUID point, Judgment judgment) {
        return new ChecklistJudgment("C", point, judgment, judgment == Judgment.NOT_ASSESSED ? null : "words here ok",
                judgment == Judgment.NOT_ASSESSED ? null : "why", null);
    }

    @Test
    void aPointPassesWhenEveryRequiredItemPassesAndFailsOnAnyFail() {
        var points = rule.byKnowledgePoint(List.of(item(POINT_A, Judgment.PASS), item(POINT_A, Judgment.PASS),
                item(POINT_B, Judgment.PASS), item(POINT_B, Judgment.FAIL)), Map.of());

        assertEquals(List.of(POINT_A, POINT_B), points.stream().map(WritingGrade.KnowledgeJudgment::knowledgePointId).toList());
        assertEquals(Judgment.PASS, points.get(0).judgment());
        assertEquals(Judgment.FAIL, points.get(1).judgment());
    }

    @Test
    void aRequiredItemThatWasNotAssessedLeavesThePointNotAssessed() {
        var points = rule.byKnowledgePoint(List.of(item(POINT_A, Judgment.PASS), item(POINT_A, Judgment.NOT_ASSESSED)),
                Map.of());

        assertEquals(Judgment.NOT_ASSESSED, points.getFirst().judgment());
    }

    @Test
    void optionalItemsDoNotDecideThePoint() {
        var points = rule.byKnowledgePoint(List.of(item(POINT_A, Judgment.PASS), optional(POINT_A, Judgment.FAIL),
                optional(POINT_A, Judgment.NOT_ASSESSED)), Map.of());

        assertEquals(Judgment.PASS, points.getFirst().judgment());
    }

    private static ChecklistJudgment optional(UUID point, Judgment judgment) {
        ChecklistJudgment item = item(point, judgment);
        return new ChecklistJudgment(item.code(), point, judgment, item.excerpt(), item.reason(), null, false);
    }

    @Test
    void aPointWithNoAssessedItemIsNotAssessedAndCarriesNoQuotation() {
        var points = rule.byKnowledgePoint(List.of(item(POINT_A, Judgment.NOT_ASSESSED)), Map.of());

        assertEquals(Judgment.NOT_ASSESSED, points.getFirst().judgment());
        assertNull(points.getFirst().excerpt());
        assertNull(points.getFirst().reason());
    }

    @Test
    void itemsWithoutAPointBelongToNoPointAndLabelsNameThePoints() {
        var points = rule.byKnowledgePoint(List.of(item(null, Judgment.PASS), item(POINT_A, Judgment.PASS)),
                Map.of(POINT_A, new ShortChecklistRule.Label("W_A", "Point A")));

        assertEquals(1, points.size());
        assertEquals("W_A", points.getFirst().code());
        assertEquals("Point A", points.getFirst().name());
    }
}
