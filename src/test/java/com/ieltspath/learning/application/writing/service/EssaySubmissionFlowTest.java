package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LlmUsageQuota;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EssaySubmissionFlowTest {
    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final LlmUsageQuota quota = mock(LlmUsageQuota.class);
    private final AccessClient points = mock(AccessClient.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final EssaySubmissionFlow flow = new EssaySubmissionFlow(essays, quota, points,
            WritingSettings.defaults(), metrics);

    @BeforeEach
    void setUp() {
        when(quota.tryConsume(any(), any(), eq(EssaySubmissionFlow.USAGE_KIND), eq(20))).thenReturn(true);
        when(essays.save(any())).thenReturn(true);
    }

    @Test
    void aFailureIsRecordedAndCountedUnderItsReason() {
        WritingSubmission submission = submission();

        flow.storeFailure(submission, "INVALID_GRADE");

        assertEquals(com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus.FAILED, submission.status());
        verify(essays).save(submission);
        assertEquals(1.0, metrics.counter("learning.writing.grading", "outcome", "INVALID_GRADE", "source", "free").count());
    }

    @Test
    void aStoredGradeRecordsTheOutcomeAndTheCorrectionCount() {
        WritingGrade grade = new WritingGrade(List.of(), List.of(
                new WritingGrade.Correction("wrong", "right", "GRAMMAR")), "summary", new BigDecimal("6.0"));

        assertTrue(flow.storeGrade(submission(), grade, "RUBRIC@1+tplv1"));

        assertEquals(1.0, metrics.counter("learning.writing.grading", "outcome", "GRADED", "source", "free").count());
        assertEquals(1, metrics.summary("learning.writing.corrections").count());
        assertEquals(1.0, metrics.summary("learning.writing.corrections").totalAmount());
    }

    @Test
    void aGradeForAnEssayAnotherRequestTookOverIsNotStored() {
        when(essays.save(any())).thenReturn(false);

        assertFalse(flow.storeGrade(submission(), new WritingGrade(List.of(), List.of(), "summary", new BigDecimal("6.0")),
                "RUBRIC@1"));
        assertEquals(0.0, metrics.counter("learning.writing.grading", "outcome", "GRADED", "source", "free").count());
    }

    @Test
    void anEssayThatCostsNothingCountsAgainstThePremiumLimit() {
        WritingSettings settings = new WritingSettings(3, 50, 1000, 10000, 120, 4, 9, "Asia/Ho_Chi_Minh", 2);
        EssaySubmissionFlow limited = new EssaySubmissionFlow(essays, quota, points, settings, metrics);
        LocalDate day = limited.quotaDay();
        WritingSubmission paid = submission();
        WritingSubmission premium = WritingSubmission.startFree(UUID.randomUUID(), paid.userId(), UUID.randomUUID(),
                "An essay", 250, paid.prompt(), 0, java.time.Instant.now());

        limited.takeDailyUnit(paid, day);
        limited.takeDailyUnit(premium, day);

        verify(quota).tryConsume(paid.userId(), day, EssaySubmissionFlow.USAGE_KIND, 4);
        verify(quota).tryConsume(paid.userId(), day, EssaySubmissionFlow.USAGE_KIND, 9);
    }

    @Test
    void premiumWritingCompletesWithNoDebitOrLedgerEntry() {
        EssayPrompt prompt = new EssayPrompt(UUID.randomUUID(), "Write an essay.", "TASK_2", 250,
                new BigDecimal("5.5"), null, null, List.of(), List.of());
        WritingSubmission premium = WritingSubmission.startFree(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "An essay", 250, prompt, flow.pointCost(true), java.time.Instant.now());
        WritingGrade grade = new WritingGrade(List.of(), List.of(), "summary", new BigDecimal("6.0"));

        flow.requireBalance(true);
        flow.storeGrade(premium, grade, "RUBRIC@1+tplv1");
        flow.charge(premium, "premium-writing", "Writing grading", (submission, ledger) -> {
            submission.markGraded(ledger);
            return null;
        });

        assertEquals(0, premium.pointCost());
        assertEquals(com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus.GRADED, premium.status());
        verify(points, org.mockito.Mockito.never()).balance();
        verify(points, org.mockito.Mockito.never()).debit(any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), any(), any());
    }

    private static EssayPrompt shortPrompt(Integer min, Integer max) {
        return new EssayPrompt(UUID.randomUUID(), "Describe the chart.", "SHORT", min, null, null, "Sample", List.of(),
                List.of(), UUID.randomUUID(), "PARAGRAPH", max,
                List.of(new EssayPrompt.ChecklistItem("A", UUID.randomUUID(), "Does A")));
    }

    private static String words(int count) {
        return "word ".repeat(count).trim();
    }

    private static String codeOf(Runnable action) {
        return assertThrows(LearningRequestException.class, action::run).getCode();
    }

    @Test
    void aShortPromptIsHeldToItsOwnWordRange() {
        EssayPrompt prompt = shortPrompt(20, 80);

        assertEquals(20, flow.validate(prompt, words(20)));
        assertEquals(80, flow.validate(prompt, words(80)));
        assertEquals("ESSAY_TOO_SHORT", codeOf(() -> flow.validate(prompt, words(19))));
        assertEquals("ESSAY_TOO_LONG", codeOf(() -> flow.validate(prompt, words(81))));
        assertEquals("ESSAY_EMPTY", codeOf(() -> flow.validate(prompt, "  ")));
    }

    @Test
    void theGlobalFiftyWordMinimumDoesNotApplyToAShortPrompt() {
        assertEquals(10, flow.validate(shortPrompt(10, 40), words(10)));
        assertEquals("ESSAY_TOO_SHORT", codeOf(() -> flow.validate(
                new EssayPrompt(UUID.randomUUID(), "Q", "TASK_2", 250, new BigDecimal("6.0"), null, null, List.of(),
                        List.of()), words(10))));
    }

    @Test
    void aShortPromptHasACharacterCapThatFollowsItsMaxWords() {
        EssayPrompt prompt = shortPrompt(1, 10);
        String longWord = "x".repeat(EssaySubmissionFlow.CHARS_PER_MAX_WORD * 10 + 1);

        assertEquals(1, flow.validate(prompt, "x".repeat(EssaySubmissionFlow.CHARS_PER_MAX_WORD * 10)));
        assertEquals("ESSAY_TOO_LONG", codeOf(() -> flow.validate(prompt, longWord)));
        // The same text is fine for a prompt with a wider range, and never beyond the global character limit.
        assertEquals(1, flow.validate(shortPrompt(1, 100), longWord));
        assertEquals("ESSAY_TOO_LONG", codeOf(() -> flow.validate(shortPrompt(1, 5000), "x".repeat(10001))));
    }

    @Test
    void aShortPromptWithoutAUsableRangeOrChecklistCannotBeAnswered() {
        for (EssayPrompt broken : List.of(shortPrompt(null, 80), shortPrompt(20, null), shortPrompt(0, 80),
                shortPrompt(81, 80),
                new EssayPrompt(UUID.randomUUID(), "Q", "SHORT", 20, null, null, null, List.of(), List.of(),
                        UUID.randomUUID(), "PARAGRAPH", 80, List.of()))) {
            LearningRequestException refused = assertThrows(LearningRequestException.class,
                    () -> flow.validate(broken, words(30)));
            assertEquals(503, refused.getStatus());
            assertEquals("ESSAY_PROMPT_INVALID", refused.getCode());
        }
    }

    @Test
    void otherPromptsKeepTheGlobalRulesUnchanged() {
        EssayPrompt task2 = new EssayPrompt(UUID.randomUUID(), "Q", "TASK_2", 250, new BigDecimal("6.0"), null, null,
                List.of(), List.of());

        assertEquals(50, flow.validate(task2, words(50)));
        assertEquals("ESSAY_TOO_SHORT", codeOf(() -> flow.validate(task2, words(49))));
        assertEquals("ESSAY_TOO_LONG", codeOf(() -> flow.validate(task2, words(1001))));
        assertEquals(50, flow.validate((EssayPrompt) null, words(50)));
    }

    @Test
    void textThatEveryPromptRejectsIsRefusedBeforeThePromptIsKnown() {
        flow.requireText(words(3));

        assertEquals("ESSAY_EMPTY", codeOf(() -> flow.requireText(" ")));
        assertEquals("ESSAY_EMPTY", codeOf(() -> flow.requireText(null)));
        assertEquals("ESSAY_TOO_LONG", codeOf(() -> flow.requireText("x".repeat(10001))));
    }

    @Test
    void feesAreTheSameForAShortPrompt() {
        assertEquals(3, flow.pointCost(false));
        assertEquals(0, flow.pointCost(true));
        WritingSubmission first = WritingSubmission.startFree(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                words(30), 30, shortPrompt(20, 80), flow.pointCost(false), java.time.Instant.now());
        WritingSubmission revision = WritingSubmission.startFree(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                words(30), 30, shortPrompt(20, 80), flow.pointCost(false), java.time.Instant.now());
        WritingSubmission premium = WritingSubmission.startFree(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                words(30), 30, shortPrompt(20, 80), flow.pointCost(true), java.time.Instant.now());

        assertEquals(3, first.pointCost());
        assertEquals(3, revision.pointCost());
        assertEquals(0, premium.pointCost());
        when(points.balance()).thenReturn(2L);
        assertEquals("INSUFFICIENT_POINTS", codeOf(() -> flow.requireBalance(false)));
        flow.requireBalance(true);
    }

    private static WritingSubmission submission() {
        EssayPrompt prompt = new EssayPrompt(UUID.randomUUID(), "Write an essay.", "TASK_2", 250,
                new BigDecimal("5.5"), null, null, List.of(), List.of());
        return WritingSubmission.startFree(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "An essay", 250, prompt, 3, java.time.Instant.now());
    }
}
