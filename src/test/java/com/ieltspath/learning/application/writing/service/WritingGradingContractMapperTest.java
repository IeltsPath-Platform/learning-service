package com.ieltspath.learning.application.writing.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.ieltspath.events.grading.WritingGradeV1;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import com.ieltspath.learning.domain.writing.vo.WritingGrade.Judgment;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class WritingGradingContractMapperTest {
    private static final BigDecimal BAND = new BigDecimal("6.0");
    private static final UUID POINT = UUID.randomUUID();

    private final ObjectMapper json = JsonMapper.builder().findAndAddModules().build();
    private final WritingGradingContractMapper mapper = new WritingGradingContractMapper(json);

    /** Every part of a grade is filled in, so a field that is renamed on either side shows up as a difference. */
    @Test
    void aGradeSurvivesTheContractUnchanged() {
        var judgment = new WritingGrade.KnowledgeJudgment(POINT, "KP", "Name", Judgment.FAIL, "excerpt", "reason");
        var grade = new WritingGrade(
                List.of(new WritingGrade.Criterion("TA", BAND, List.of("s"), List.of("i"), POINT, List.of(judgment),
                        List.of("evidence"), "descriptor", new WritingGrade.NextBand(new BigDecimal("7.0"), "next"))),
                List.of(new WritingGrade.Correction("wrong", "right", "GRA", "E1", "Error", "hint", 2, POINT, "KP",
                        "reason", WritingGrade.Correction.ERROR, true)),
                "summary", BAND,
                List.of(new WritingGrade.StudyPoint("AI", "TA", BAND, POINT, "KP", "Name", "title", "reason", "excerpt",
                        POINT)),
                "kpj3", "model",
                List.of(new WritingGrade.AppliedBandLimit("TOO_SHORT", "TA", new BigDecimal("5.0"), BAND, "message")),
                List.of(new WritingGrade.Priority("title", "why", List.of("excerpt"), "do", List.of("E1"))),
                List.of(new WritingGrade.ErrorExample("E1", "wrong", "right")),
                new WritingGrade.Task1Checks(List.of(new WritingGrade.DataCheck("excerpt", "WRONG", "95%")), 3, true,
                        false, true, "I think"),
                new WritingGrade.Task2Checks(List.of(new WritingGrade.QuestionPart("part", "PARTIAL", "excerpt")),
                        new WritingGrade.Position(true, true, "excerpt", false, "conflict"),
                        List.of(new WritingGrade.OutlineItem("BODY", "idea", true, "excerpt"))),
                List.of(judgment),
                List.of(new WritingGrade.ChecklistJudgment("C1", POINT, Judgment.PASS, "excerpt", "reason", "fix", false)),
                "rewrite");

        WritingGradeV1 contract = json.copy().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).convertValue(grade, WritingGradeV1.class);

        assertEquals(grade, mapper.toGrade(contract));
    }

    @Test
    void aShortWritingRequestCarriesWhatTheAnswerIsJudgedAgainst() {
        UUID question = UUID.randomUUID();
        UUID learner = UUID.randomUUID();
        var prompt = new EssayPrompt(question, "Write an email.", EssayPrompt.SHORT, 40, null, null, "sample",
                List.of(), List.of(POINT), UUID.randomUUID(), "EMAIL", 60,
                List.of(new EssayPrompt.ChecklistItem("C1", POINT, "Greets the reader", false)));
        var essay = WritingSubmission.startFree(UUID.randomUUID(), learner, UUID.randomUUID(), "Dear Anna", 2, prompt, 3,
                Instant.now());
        UUID request = UUID.randomUUID();

        var event = mapper.toRequest(request, essay, Instant.now());

        assertEquals(request, event.eventId());
        assertEquals("learning", event.data().requester());
        assertEquals(essay.id(), event.data().subjectId());
        assertEquals(learner, event.data().userId());
        assertFalse(event.data().countsAgainstDailyLimit());
        assertEquals("Dear Anna", event.data().essayText());
        assertEquals(question, event.data().prompt().questionVersionId());
        assertEquals("SHORT", event.data().prompt().task());
        assertEquals(40, event.data().prompt().minWords());
        assertEquals(60, event.data().prompt().maxWords());
        assertEquals("EMAIL", event.data().prompt().format());
        assertEquals(List.of(POINT), event.data().prompt().knowledgePointIds());
        var item = event.data().prompt().checklist().getFirst();
        assertEquals("Greets the reader", item.criterion());
        assertFalse(item.required());
    }
}
