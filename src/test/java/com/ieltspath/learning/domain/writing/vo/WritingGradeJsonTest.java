package com.ieltspath.learning.domain.writing.vo;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stored grades are JSON; ones written before criteria carried a knowledge point must still read. */
class WritingGradeJsonTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void aCriterionStoredWithoutAKnowledgePointReadsAsNull() throws Exception {
        var stored = "{\"code\":\"TR\",\"band\":6.5,\"strengths\":[],\"improvements\":[\"Add examples\"]}";

        var criterion = json.readValue(stored, WritingGrade.Criterion.class);

        assertEquals("TR", criterion.code());
        assertEquals(new BigDecimal("6.5"), criterion.band());
        assertNull(criterion.knowledgePointId());
    }

    @Test
    void aCriterionKeepsItsKnowledgePointThroughStorage() throws Exception {
        var point = UUID.randomUUID();
        var criterion = new WritingGrade.Criterion("CC", new BigDecimal("6.0"), List.of(), List.of("Link ideas"), point);

        var restored = json.readValue(json.writeValueAsString(criterion), WritingGrade.Criterion.class);

        assertEquals(criterion, restored);
        assertEquals(point, restored.knowledgePointId());
    }

    @Test
    void studyPointsSurviveStorage() throws Exception {
        var points = List.of(new WritingGrade.StudyPoint("CRITERION", "CC", new BigDecimal("5.5"), UUID.randomUUID(),
                "DEMO_WRITING_CRITERION_CC", "Mạch lạc và liên kết (CC)", "Mạch lạc và liên kết (CC)", "Nối câu"),
                new WritingGrade.StudyPoint("AI", null, null, null, null, null, "Linking", "Use linkers"));
        var grade = new WritingGrade(List.of(), List.of(), "Summary", new BigDecimal("6.0"), points);
        assertEquals(grade, json.readValue(json.writeValueAsString(grade), WritingGrade.class));
    }

    @Test
    void aGradeStoredWithoutStudyPointsReadsAsEmpty() throws Exception {
        var grade = json.readValue("{\"criteria\":[],\"corrections\":[],\"summary\":\"x\",\"overallBand\":6.0}", WritingGrade.class);
        assertEquals(List.of(), grade.studyPoints());
    }

    @Test
    void criterionJudgmentsSurviveStorage() throws Exception {
        var point = UUID.randomUUID();
        var criterion = new WritingGrade.Criterion("CC", new BigDecimal("6.0"), List.of(), List.of(), null,
                List.of(new WritingGrade.KnowledgeJudgment(point, "LINKING", "Linking",
                        WritingGrade.Judgment.FAIL, "use a linker", "reason")));

        assertEquals(criterion, json.readValue(json.writeValueAsString(criterion), WritingGrade.Criterion.class));
    }

    @Test
    void aCriterionStoredWithoutJudgmentsReadsAsEmpty() throws Exception {
        var stored = "{\"code\":\"CC\",\"band\":6.0,\"strengths\":[],\"improvements\":[]}";
        var criterion = json.readValue(stored, WritingGrade.Criterion.class);
        assertEquals(List.of(), criterion.knowledgePointJudgments());
    }

    @Test
    void knowledgePointStudyPointSurvivesStorage() throws Exception {
        var point = new WritingGrade.StudyPoint(WritingGrade.StudyPoint.KNOWLEDGE_POINT, "CC",
                new BigDecimal("5.5"), UUID.randomUUID(), "LINKING", "Linking", "Linking", "reason", "excerpt",
                UUID.randomUUID());
        assertEquals(point, json.readValue(json.writeValueAsString(point), WritingGrade.StudyPoint.class));
    }

    @Test
    void aCorrectionKeepsItsSuggestedTextThroughStorage() throws Exception {
        var correction = new WritingGrade.Correction("It have", "It has", "GRAMMAR", "SUBJECT_VERB_AGREEMENT",
                "Sai hòa hợp chủ ngữ và động từ", "hint", 2, null, null, "It is singular.",
                WritingGrade.Correction.ERROR);

        var stored = json.writeValueAsString(correction);

        assertTrue(json.readTree(stored).path("suggestion").isTextual(), stored);
        assertEquals(correction, json.readValue(stored, WritingGrade.Correction.class));
    }

    @Test
    void aSuggestionKeepsItsTextAndItsCertaintyThroughStorage() throws Exception {
        var correction = new WritingGrade.Correction("big", "considerable", "VOCABULARY", "WORD_CHOICE", "Word choice",
                "hint", 1, null, null, "More precise.", WritingGrade.Correction.SUGGESTION);

        var restored = json.readValue(json.writeValueAsString(correction), WritingGrade.Correction.class);

        assertEquals("considerable", restored.suggestion());
        assertTrue(restored.suggestionOnly());
    }

    @Test
    void aGradeStoredWithoutJudgmentVersionReadsAsNull() throws Exception {
        var grade = json.readValue("{\"criteria\":[],\"corrections\":[],\"summary\":\"x\",\"overallBand\":6.0}",
                WritingGrade.class);
        assertNull(grade.judgmentVersion());
    }

    @Test
    void theJudgmentsOfTheQuestionPointsSurviveStorage() throws Exception {
        var judgment = new WritingGrade.KnowledgeJudgment(UUID.randomUUID(), "TOPIC", "Topic sentence",
                WritingGrade.Judgment.FAIL, "a quote", "reason");
        var grade = new WritingGrade(List.of(), List.of(), "Summary", new BigDecimal("6.0"), List.of(), "kpj3", null,
                List.of(), List.of(), List.of(), null, null, List.of(judgment));

        var restored = json.readValue(json.writeValueAsString(grade), WritingGrade.class);

        assertEquals(List.of(judgment), restored.taskKnowledgePointJudgments());
        assertEquals("kpj3", restored.judgmentVersion());
    }

    @Test
    void aShortGradeKeepsItsChecklistAndRewriteThroughStorage() throws Exception {
        var item = new WritingGrade.ChecklistJudgment("OV_TREND", UUID.randomUUID(), WritingGrade.Judgment.FAIL,
                "sales rose", "Thiếu xu hướng.", "Nêu xu hướng chính.");
        var unassessed = new WritingGrade.ChecklistJudgment("DATA", null, WritingGrade.Judgment.NOT_ASSESSED, null, null,
                null);
        var grade = new WritingGrade(List.of(), List.of(), "Summary", null).withChecklist(List.of(item, unassessed),
                "Sales rose sharply.");

        var stored = json.writeValueAsString(grade);
        var restored = json.readValue(stored, WritingGrade.class);

        assertEquals(grade, restored);
        assertEquals(List.of(item, unassessed), restored.checklist());
        assertEquals("Sales rose sharply.", restored.rewrite());
        assertTrue(json.readTree(stored).path("overallBand").isNull());
        assertTrue(json.readTree(stored).path("checklistPassed").isMissingNode(), "the pass rule is not stored");
    }

    @Test
    void aGradeStoredBeforeShortWritingReadsWithAnEmptyChecklistAndNoRewrite() throws Exception {
        var grade = json.readValue("{\"criteria\":[],\"corrections\":[],\"summary\":\"x\",\"overallBand\":6.0}",
                WritingGrade.class);

        assertEquals(List.of(), grade.checklist());
        assertNull(grade.rewrite());
    }

    @Test
    void aGradeOfTheOlderKindKeepsItsCriterionJudgmentsAndHasNoQuestionPointJudgments() throws Exception {
        var point = UUID.randomUUID();
        var stored = "{\"criteria\":[{\"code\":\"CC\",\"band\":6.0,\"strengths\":[],\"improvements\":[],"
                + "\"knowledgePointJudgments\":[{\"knowledgePointId\":\"" + point + "\",\"code\":\"LINKING\","
                + "\"name\":\"Linking\",\"judgment\":\"FAIL\",\"excerpt\":\"however\",\"reason\":\"r\"}]}],"
                + "\"corrections\":[],\"summary\":\"x\",\"overallBand\":6.0,\"judgmentVersion\":\"kpj2\"}";

        var grade = json.readValue(stored, WritingGrade.class);

        assertEquals("kpj2", grade.judgmentVersion());
        assertEquals(point, grade.criteria().getFirst().knowledgePointJudgments().getFirst().knowledgePointId());
        assertEquals(List.of(), grade.taskKnowledgePointJudgments());
    }
}
