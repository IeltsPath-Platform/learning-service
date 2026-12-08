package com.ieltspath.learning.domain.writing.service;

import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WritingFailureQuoteTest {
    private static final UUID POINT = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    private final WritingFailureQuote quotes = new WritingFailureQuote();

    private static WritingGrade grade(List<WritingGrade.Criterion> criteria, List<WritingGrade.Correction> corrections) {
        return new WritingGrade(criteria, corrections, "ok", new BigDecimal("6.0"));
    }

    private static WritingGrade.ChecklistJudgment item(UUID point, WritingGrade.Judgment judgment, String excerpt) {
        return new WritingGrade.ChecklistJudgment("ITEM", point, judgment, excerpt, "Because", "Write it so");
    }

    private static WritingGrade.KnowledgeJudgment judgment(UUID point, WritingGrade.Judgment value, String excerpt) {
        return new WritingGrade.KnowledgeJudgment(point, "CODE", "Name", value, excerpt, "The reason");
    }

    private static WritingGrade.Correction correction(UUID point, String excerpt, String certainty) {
        return new WritingGrade.Correction(excerpt, "A better phrase", "GRAMMAR", "ARTICLE", "Article", "Add the article",
                2, point, null, "Missing article", certainty);
    }

    @Test
    void aFailedChecklistItemOfThePointGivesItsSentenceReasonAndFix() {
        var grade = grade(List.of(), List.of()).withChecklist(List.of(item(POINT, WritingGrade.Judgment.FAIL, "I has a dog")),
                "A rewrite");

        var quote = quotes.find(grade, Set.of(POINT)).orElseThrow();

        assertEquals("I has a dog", quote.excerpt());
        assertEquals("Because", quote.reason());
        assertEquals("Write it so", quote.fix());
    }

    @Test
    void aChecklistItemOfAnotherPointOrThatPassedGivesNothing() {
        var grade = grade(List.of(), List.of()).withChecklist(List.of(
                item(OTHER, WritingGrade.Judgment.FAIL, "Wrong point"),
                item(POINT, WritingGrade.Judgment.PASS, "Fine sentence")), null);

        assertTrue(quotes.find(grade, Set.of(POINT)).isEmpty());
    }

    @Test
    void aFailedItemThatQuotesNothingGivesNothing() {
        var grade = grade(List.of(), List.of()).withChecklist(List.of(
                item(POINT, WritingGrade.Judgment.FAIL, null), item(POINT, WritingGrade.Judgment.FAIL, "  ")), null);

        assertTrue(quotes.find(grade, Set.of(POINT)).isEmpty());
    }

    @Test
    void aFailedQuestionPointJudgmentIsUsedAfterTheChecklist() {
        var grade = grade(List.of(), List.of()).withTaskKnowledgePointJudgments(
                List.of(judgment(POINT, WritingGrade.Judgment.FAIL, "The cities is big")), List.of(), "v");

        var quote = quotes.find(grade, Set.of(POINT)).orElseThrow();

        assertEquals("The cities is big", quote.excerpt());
        assertEquals("The reason", quote.reason());
        assertNull(quote.fix());
    }

    @Test
    void aFailedSubJudgmentOfACriterionIsUsedWhenNothingElseQuotes() {
        var criterion = new WritingGrade.Criterion("GRA", new BigDecimal("5.0"), List.of(), List.of(), OTHER,
                List.of(judgment(POINT, WritingGrade.Judgment.FAIL, "He go home")));

        var quote = quotes.find(grade(List.of(criterion), List.of()), Set.of(POINT)).orElseThrow();

        assertEquals("He go home", quote.excerpt());
    }

    @Test
    void anErrorMarkedAgainstThePointIsTheLastResort() {
        var grade = grade(List.of(), List.of(correction(OTHER, "Other error", "ERROR"),
                correction(POINT, "Suggestion only", WritingGrade.Correction.SUGGESTION),
                correction(POINT, "An apple", "ERROR")));

        var quote = quotes.find(grade, Set.of(POINT)).orElseThrow();

        assertEquals("An apple", quote.excerpt());
        assertEquals("Missing article", quote.reason());
        assertEquals("A better phrase", quote.fix());
    }

    @Test
    void aBandOnlyGradeOrNoPointsGivesNothing() {
        var criterion = new WritingGrade.Criterion("LR", new BigDecimal("4.5"), List.of(), List.of(), POINT);

        assertTrue(quotes.find(grade(List.of(criterion), List.of()), Set.of(POINT)).isEmpty());
        assertTrue(quotes.find(grade(List.of(), List.of(correction(POINT, "An apple", "ERROR"))), Set.of()).isEmpty());
        assertTrue(quotes.find(null, Set.of(POINT)).isEmpty());
    }

    @Test
    void aQuoteNeedsAnExcerpt() {
        assertThrows(IllegalArgumentException.class, () -> new WritingFailureQuote.Quote(" ", null, null));
    }
}
