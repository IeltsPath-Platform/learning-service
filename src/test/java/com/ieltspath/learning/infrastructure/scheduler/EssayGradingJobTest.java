package com.ieltspath.learning.infrastructure.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LlmUsageQuota;
import com.ieltspath.learning.application.writing.exception.WritingGradingException;
import com.ieltspath.learning.application.writing.port.EssayGradingJobStore;
import com.ieltspath.learning.application.writing.service.EssayGrader;
import com.ieltspath.learning.application.writing.service.WritingSettings;
import com.ieltspath.learning.domain.mockexam.entity.MockExamStart;
import com.ieltspath.learning.domain.mockexam.repository.MockExamStartRepository;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EssayGradingJobTest {
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
    private final EssayGradingJobStore jobs = mock(EssayGradingJobStore.class);
    private final EssayGrader grader = mock(EssayGrader.class);
    private final LlmUsageQuota quota = mock(LlmUsageQuota.class);
    private final AccessClient access = mock(AccessClient.class);
    private final MockExamStartRepository mockStarts = mock(MockExamStartRepository.class);
    private final Instant now = Instant.parse("2026-12-04T03:00:00Z");
    private final LocalDate today = LocalDate.of(2026, 12, 4);
    private final UUID userId = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();
    private final UUID itemId = UUID.randomUUID();

    @Test
    void keepsTheWholeGradeAndSendsAssessmentTheBandAndComments() throws Exception {
        claim(1);
        when(grader.available()).thenReturn(true);
        var grade = new WritingGrade(List.of(new WritingGrade.Criterion("TA", new BigDecimal("6.0"), List.of("Clear."),
                List.of("Add an overview."), null, List.of(), List.of(), null, null)), List.of(), "A fair answer.",
                new BigDecimal("6.0"), List.of(), null, "model", List.of(), List.of(), List.of(), null, null, List.of());
        when(grader.grade(any(), anyString())).thenReturn(new EssayGrader.GradedEssay(grade, "WT2@1+tpl3"));

        job().poll();

        ArgumentCaptor<String> stored = ArgumentCaptor.forClass(String.class);
        verify(jobs).complete(eq(eventId), eq("GRADED"), isNull(), stored.capture(),
                argThat(event -> event.payload().contains("Clear. Add an overview.")
                        && event.payload().contains("WT2@1+tpl3")));
        // What is stored must read back, since the report is built from it.
        List<TestEssayGrade> essays = json.readValue(stored.getValue(), json.getTypeFactory()
                .constructCollectionType(List.class, TestEssayGrade.class));
        assertEquals(grade, essays.getFirst().grade());
        assertEquals(3, essays.getFirst().wordCount());
    }

    @Test
    void triesAgainThenTellsAssessmentTheEssayWasNotGraded() throws Exception {
        when(grader.available()).thenReturn(true);
        when(grader.grade(any(), anyString())).thenThrow(new WritingGradingException("INVALID_GRADE"));

        claim(1);
        job().poll();
        verify(jobs).retry(eq(eventId), eq("INVALID_GRADE"), any());
        verify(jobs, never()).complete(any(), anyString(), any(), any(), any());

        claim(4);
        job().poll();
        verify(jobs).complete(eq(eventId), eq("FAILED"), eq("INVALID_GRADE"), anyString(),
                argThat(event -> event.payload().contains("\"status\":\"FAILED\"")));
    }

    @Test
    void theDelayBeforeEachNewTryDoublesStartingAtThirtySeconds() throws Exception {
        when(grader.available()).thenReturn(true);
        when(grader.grade(any(), anyString())).thenThrow(new WritingGradingException("LLM_UNAVAILABLE"));

        for (int attempt = 1; attempt <= 3; attempt++) {
            claim(attempt);
            job().poll();
        }

        var next = ArgumentCaptor.forClass(Instant.class);
        verify(jobs, org.mockito.Mockito.times(3)).retry(eq(eventId), eq("LLM_UNAVAILABLE"), next.capture());
        List<Long> delays = next.getAllValues().stream().map(at -> Duration.between(Instant.now(), at).getSeconds())
                .toList();
        assertTrue(delays.get(0) <= 30 && delays.get(0) >= 28, "first delay is about 30 s: " + delays);
        assertTrue(delays.get(1) <= 60 && delays.get(1) >= 58, "second delay is about 60 s: " + delays);
        assertTrue(delays.get(2) <= 120 && delays.get(2) >= 118, "third delay is about 120 s: " + delays);
    }

    @Test
    void anEssayGradedAfterTwoFailedTriesIsPublishedAsGraded() throws Exception {
        when(grader.available()).thenReturn(true);
        var grade = new WritingGrade(List.of(new WritingGrade.Criterion("TA", new BigDecimal("6.0"), List.of("Clear."),
                List.of("Add an overview."), null, List.of(), List.of(), null, null)), List.of(), "A fair answer.",
                new BigDecimal("6.0"), List.of(), null, "model", List.of(), List.of(), List.of(), null, null, List.of());
        when(grader.grade(any(), anyString()))
                .thenThrow(new WritingGradingException("LLM_UNAVAILABLE"))
                .thenThrow(new WritingGradingException("LLM_UNAVAILABLE"))
                .thenReturn(new EssayGrader.GradedEssay(grade, "WT2@1+tpl3"));

        for (int attempt = 1; attempt <= 3; attempt++) {
            claim(attempt);
            job().poll();
        }

        verify(jobs, org.mockito.Mockito.times(2)).retry(eq(eventId), eq("LLM_UNAVAILABLE"), any());
        verify(jobs).complete(eq(eventId), eq("GRADED"), isNull(), anyString(), any());
    }

    @Test
    void aLearnerPastTheDailyAllowanceIsNotGradedAndNotTriedAgain() throws Exception {
        claim(1);
        when(grader.available()).thenReturn(true);
        when(quota.tryConsume(eq(userId), eq(today), eq("ASSESSMENT_ESSAY"), eq(20))).thenReturn(false);

        job().poll();

        verify(grader, never()).grade(any(), anyString());
        verify(jobs, never()).retry(any(), any(), any());
        verify(quota, never()).release(any(), any(), anyString());
        verify(jobs).complete(eq(eventId), eq("FAILED"), eq("DAILY_LIMIT_REACHED"), anyString(),
                argThat(event -> event.payload().contains("DAILY_LIMIT_REACHED")));
    }

    @Test
    void aPremiumLearnerHasTheLargerAllowance() throws Exception {
        claim(1);
        when(grader.available()).thenReturn(true);
        when(access.premiumOf(userId)).thenReturn(true);
        when(grader.grade(any(), anyString())).thenThrow(new WritingGradingException("INVALID_GRADE"));

        job().poll();

        verify(quota).tryConsume(userId, today, "ASSESSMENT_ESSAY", 40);
    }

    @Test
    void whenAccessDoesNotAnswerTheOrdinaryAllowanceApplies() throws Exception {
        claim(1);
        when(grader.available()).thenReturn(true);
        when(access.premiumOf(userId)).thenThrow(new IllegalStateException("down"));
        when(grader.grade(any(), anyString())).thenThrow(new WritingGradingException("INVALID_GRADE"));

        job().poll();

        verify(quota).tryConsume(userId, today, "ASSESSMENT_ESSAY", 20);
    }

    @Test
    void aTryThatGaveNoGradeGivesItsUnitBackAndAGradedEssayKeepsIt() throws Exception {
        claim(1);
        when(grader.available()).thenReturn(true);
        when(grader.grade(any(), anyString())).thenThrow(new WritingGradingException("LLM_UNAVAILABLE"));

        job().poll();

        verify(quota).release(userId, today, "ASSESSMENT_ESSAY");
    }

    @Test
    void aGradedEssayKeepsItsUnit() throws Exception {
        claim(1);
        when(grader.available()).thenReturn(true);
        var grade = new WritingGrade(List.of(new WritingGrade.Criterion("TA", new BigDecimal("6.0"), List.of("Clear."),
                List.of("Add an overview."), null, List.of(), List.of(), null, null)), List.of(), "A fair answer.",
                new BigDecimal("6.0"), List.of(), null, "model", List.of(), List.of(), List.of(), null, null, List.of());
        when(grader.grade(any(), anyString())).thenReturn(new EssayGrader.GradedEssay(grade, "WT2@1+tpl3"));

        job().poll();

        verify(quota).tryConsume(userId, today, "ASSESSMENT_ESSAY", 20);
        verify(quota, never()).release(any(), any(), anyString());
    }

    @Test
    void theEssaysOfAMockExamAreGradedWithoutTakingTheDailyAllowance() throws Exception {
        claim(1);
        when(grader.available()).thenReturn(true);
        when(mockStarts.findByAttemptId(any())).thenReturn(java.util.Optional.of(new MockExamStart(UUID.randomUUID(),
                userId, UUID.randomUUID(), 12, UUID.randomUUID(), MockExamStart.Status.STARTED, null, UUID.randomUUID())));
        var grade = new WritingGrade(List.of(new WritingGrade.Criterion("TA", new BigDecimal("6.0"), List.of("Clear."),
                List.of("Add an overview."), null, List.of(), List.of(), null, null)), List.of(), "A fair answer.",
                new BigDecimal("6.0"), List.of(), null, "model", List.of(), List.of(), List.of(), null, null, List.of());
        when(grader.grade(any(), anyString())).thenReturn(new EssayGrader.GradedEssay(grade, "WT2@1+tpl3"));

        job().poll();

        verify(quota, never()).tryConsume(any(), any(), anyString(), anyInt());
        verify(jobs).complete(eq(eventId), eq("GRADED"), isNull(), anyString(), any());
    }

    @Test
    void anUnconfiguredGraderTakesNoUnit() throws Exception {
        claim(1);
        when(grader.available()).thenReturn(false);

        job().poll();

        verify(quota, never()).tryConsume(any(), any(), anyString(), anyInt());
    }

    @Test
    void aRequestSentAgainLongAfterTheFirstIsGradedLikeAnyOther() throws Exception {
        claim(1, Instant.now().minusSeconds(3600));
        when(grader.available()).thenReturn(true);
        when(grader.grade(any(), anyString())).thenThrow(new WritingGradingException("INVALID_GRADE"));

        job().poll();

        verify(grader).grade(any(), anyString());
    }

    @org.junit.jupiter.api.BeforeEach
    void quotaHasRoom() {
        when(quota.tryConsume(any(), any(), anyString(), anyInt())).thenReturn(true);
    }

    private EssayGradingJob job() {
        return new EssayGradingJob(jobs, grader, json, quota, access, mockStarts, WritingSettings.defaults(),
                Clock.fixed(now, ZoneId.of("UTC")), 4, 5, 30, 300, 20, 40);
    }

    private void claim(int attempts) throws Exception {
        claim(attempts, Instant.now());
    }

    private void claim(int attempts, Instant requestedAt) throws Exception {
        var request = new EssayGradingRequestedV1(eventId, EssayGradingRequestedV1.EVENT_TYPE,
                requestedAt, EssayGradingRequestedV1.SOURCE, new EssayGradingRequestedV1.Data(
                UUID.randomUUID(), userId, List.of(new EssayGradingRequestedV1.Item(itemId,
                UUID.randomUUID(), "Discuss.", "TASK_2", 250, new BigDecimal("6.0"), null, List.of(), "Cities are big."))));
        when(jobs.claimDue(anyInt(), anyInt(), any(), any())).thenReturn(List.of(new PlacementSpeakingJobStore.Job(
                eventId, request.data().attemptId(), request.data().userId(), json.writeValueAsString(request),
                attempts, "correlation", null)));
    }
}
