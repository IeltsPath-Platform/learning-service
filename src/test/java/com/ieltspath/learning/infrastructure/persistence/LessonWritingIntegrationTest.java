package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.curriculum.result.LessonResult;
import com.ieltspath.learning.application.curriculum.usecase.GetLessonUseCase;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.curriculum.usecase.SubmitLessonExerciseUseCase;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.exception.LlmUnavailableException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LlmClient;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.usecase.GetWritingSubmissionUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitLessonEssayUseCase;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The essay flow against real PostgreSQL; Content, Access and the LLM are stubs. */
@SpringBootTest(properties = {
        "spring.config.import=",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false",
        "learning.messaging.consumer-enabled=false",
        "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class LessonWritingIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db")
            .withPassword(UUID.randomUUID().toString());

    private static final byte[] INTERNAL_KEY = new byte[32];
    static {
        new SecureRandom().nextBytes(INTERNAL_KEY);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(INTERNAL_KEY));
    }

    private static final UUID USER = UUID.randomUUID();
    private static final UUID OTHER_USER = UUID.randomUUID();
    private static final UUID TOPIC = UUID.randomUUID();
    private static final UUID LESSON = UUID.randomUUID();
    private static final UUID EXERCISE_BLOCK = UUID.randomUUID();
    private static final UUID ESSAY_BLOCK = UUID.randomUUID();
    private static final UUID ESSAY_QUESTION = UUID.randomUUID();
    private static final UUID KP = UUID.randomUUID();
    private static final UUID ESSAY_KP = UUID.randomUUID();
    private static final UUID TR_KP = UUID.randomUUID();
    private static final UUID CC_KP = UUID.randomUUID();
    private static final UUID LR_KP = UUID.randomUUID();
    private static final UUID GRA_KP = UUID.randomUUID();
    private static final String ESSAY = ("Cities should plant more trees because trees cool streets, clean the air "
            + "and make people calmer. ").repeat(4);

    @Autowired JdbcTemplate jdbc;
    @Autowired com.ieltspath.learning.application.writing.service.WritingSettings writingSettings;
    @Autowired GetWritingSubmissionUseCase getWritingSubmissionUseCase;
    @Autowired SubmitLessonEssayUseCase submitLessonEssayUseCase;
    @Autowired com.ieltspath.learning.application.writing.usecase.SubmitEssayRevisionUseCase submitEssayRevisionUseCase;
    @Autowired com.ieltspath.learning.application.writing.usecase.GetEssayHistoryUseCase getEssayHistoryUseCase;
    @Autowired com.ieltspath.learning.application.study.usecase.GetLearnerReportUseCase learnerReport;
    @Autowired GetLessonUseCase getLessonUseCase;
    @Autowired SubmitLessonExerciseUseCase submitLessonExerciseUseCase;
    @Autowired RefreshLearningTopicsUseCase topics;
    @Autowired com.ieltspath.learning.domain.review.repository.ReviewItemRepository reviewItems;
    @Autowired com.ieltspath.learning.infrastructure.scheduler.WritingGradingJob writingGradingJob;
    @MockitoBean LearningContentClient content;
    @MockitoBean AccessClient access;
    @MockitoBean LlmClient llm;
    @MockitoBean com.ieltspath.learning.application.writing.port.HumanReviewClient humanReviewClient;
    @Autowired com.ieltspath.learning.application.writing.usecase.WritingExaminerFallbackUseCase examinerFallback;

    @BeforeEach
    void seed() {
        jdbc.execute("DELETE FROM examiner_fallback_sends");
        jdbc.execute("""
                TRUNCATE writing_counted_prompts, review_theory_checks, diagnostic_probes, diagnostic_sessions,review_sets, review_items, lesson_exercise_submissions, kp_evidence, lesson_progress,
                topic_progress, knowledge_point_catalog, topic_test_assignments, assessment_result_versions,
                human_review_outcomes, human_review_requests, writing_grading_requests, lesson_writing_submissions, llm_daily_usage, kp_mastery_profiles,
                question_attempt_events RESTART IDENTITY
                """);
        reset(content, access, llm);
        LearningContentClientTestSupport.stubLessonAccessSummaries(content);
        when(content.getActiveRubric(anyString())).thenAnswer(invocation -> testRubric(invocation.getArgument(0)));
        when(content.activeErrorTypes("WRITING")).thenReturn(List.of(new LearningContentClient.ErrorType("GRAMMAR",
                "Grammar", "GRAMMAR", 1, "Fix grammar")));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP), kp(ESSAY_KP)), LearningSkill.WRITING, true)));
        when(content.getTopicLessons(TOPIC)).thenReturn(List.of(new LearningContentClient.LessonSummary(LESSON, TOPIC,
                "L4", "Essay lesson", null, 1, List.of(KP, ESSAY_KP), List.of(EXERCISE_BLOCK))));
        var exercise = new LearningContentClient.Block(EXERCISE_BLOCK, "EXERCISE", 1, null, null, null,
                List.of(new LearningContentClient.Question(UUID.randomUUID(), 1, "Pick A",
                        List.of(new LearningContentClient.Option("A", "a", 1), new LearningContentClient.Option("B", "b", 2)),
                        Map.of("type", "CHOICE", "correct", "A"), null, List.of(KP))), "EXERCISE");
        var essay = new LearningContentClient.Block(ESSAY_BLOCK, "EXERCISE", 2, null, null, null,
                List.of(new LearningContentClient.Question(UUID.randomUUID(), 1, "Should cities plant more trees?",
                        null, Map.of("type", "ESSAY", "task", "TASK_2", "minWords", 250, "passBand", 6.0),
                        "Model essay", List.of(ESSAY_KP), null, null, ESSAY_QUESTION)), "ESSAY");
        when(content.getLesson(LESSON)).thenReturn(new LearningContentClient.Lesson(LESSON, TOPIC, "L4",
                "Essay lesson", null, 1, List.of(KP, ESSAY_KP), List.of(exercise, essay)));
        when(llm.configured()).thenReturn(true);
        when(access.balance()).thenReturn(30L);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenAnswer(invocation -> UUID.randomUUID());
        topics.execute(USER);
    }

    @Test
    void gradedEssayChargesOnceRecordsEvidenceAndAResendReplaysIt() {
        llmReplies(grade("6.5"));
        UUID request = UUID.randomUUID();

        WritingSubmissionResult result = sendEssay(USER, LESSON, ESSAY_BLOCK, request, ESSAY);
        assertEquals("IELTS_WRITING@1+tplv3", jdbc.queryForObject(
                "SELECT prompt_version FROM lesson_writing_submissions", String.class));

        assertEquals("GRADED", result.status());
        assertEquals(new BigDecimal("6.5"), result.overallBand());
        assertTrue(result.passed());
        assertEquals(3, result.pointsCharged());
        assertEquals("Model essay", result.sampleAnswer());
        assertEquals(List.of("TR", "CC", "LR", "GRA"), result.grade().criteria().stream().map(c -> c.code()).toList());
        verify(access).debit(eq(USER), eq(3), eq(result.submissionId()), eq("lesson-writing:" + USER + ":" + request),
                any());
        assertEquals(List.of(Map.of("source", "lesson_writing", "kp_id", ESSAY_KP, "correct", true)), jdbc.queryForList(
                "SELECT source, kp_id, correct FROM kp_evidence"));

        clearInvocations(llm, access, content);
        assertEquals(result, sendEssay(USER, LESSON, ESSAY_BLOCK, request, ESSAY));
        verifyNoInteractions(llm, access, content);
        assertEquals(result, getWritingSubmissionUseCase.execute(USER, result.submissionId()));
        assertEquals(404, assertThrows(LearningRequestException.class,
                () -> getWritingSubmissionUseCase.execute(OTHER_USER, result.submissionId())).getStatus());
    }

    @Test
    void anUnavailableGraderKeepsTheEssayForAnExaminerWithoutCharging() {
        when(llm.configured()).thenReturn(false);
        var failure = assertThrows(LearningRequestException.class, () -> submitLessonEssayUseCase.execute(
                USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY));
        assertEquals(503, failure.getStatus());
        assertNotNull(failure.getSubmissionId());
        var saved = getWritingSubmissionUseCase.execute(USER, failure.getSubmissionId());
        assertEquals("FAILED", saved.status());
        assertEquals("LLM_UNAVAILABLE", saved.failureCode());
        assertTrue(saved.examinerFallbackAvailable());
        verify(access, never()).debit(any(), anyInt(), any(), anyString(), any());
        assertEquals(0, count("llm_daily_usage"));
    }

    @Test
    void aLessonWritingBlockCompletesOnlyAfterExaminerDispatchSucceeds() {
        when(llm.configured()).thenReturn(false);
        var failure = assertThrows(LearningRequestException.class, () -> submitLessonEssayUseCase.execute(
                USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY));
        UUID id = failure.getSubmissionId();
        when(humanReviewClient.createReview(any())).thenThrow(new LearningRequestException(503,
                "HUMAN_GRADING_UNAVAILABLE", "Chưa gửi được bài."));
        assertThrows(LearningRequestException.class, () -> examinerFallback.execute(USER, id));
        assertFalse(getWritingSubmissionUseCase.execute(USER, id).status().equals("GRADED"));
        assertTrue(getWritingSubmissionUseCase.execute(USER, id).examinerFallbackAvailable());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM lesson_progress WHERE user_id=? AND completed_at IS NOT NULL", Integer.class, USER));
        org.mockito.Mockito.doReturn(UUID.randomUUID()).when(humanReviewClient).createReview(any());
        examinerFallback.execute(USER, id);
        assertFalse(getWritingSubmissionUseCase.execute(USER, id).examinerFallbackAvailable());
        assertTrue(jdbc.queryForObject("SELECT passed_block_ids::text FROM lesson_progress WHERE user_id=? AND lesson_id=?", String.class, USER, LESSON).contains(ESSAY_BLOCK.toString()));
        verify(humanReviewClient, never()).consumeCredit(any());
        verify(access, never()).debit(any(), anyInt(), any(), anyString(), any());
    }

    @Test
    void aGradedLessonEssayCountsAsADayOfActivityForTheStreakAndTheStreakQuest() {
        jdbc.update("DELETE FROM learner_streaks WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM daily_quests WHERE user_id = ?", USER);
        llmReplies(grade("6.5"));

        sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);

        assertEquals(1, jdbc.queryForObject("SELECT current_days FROM learner_streaks WHERE user_id = ?",
                Integer.class, USER), "the essay is the day's first activity");
        assertEquals(1, jdbc.queryForObject("SELECT progress FROM daily_quests WHERE user_id = ? AND type = 'STREAK'",
                Integer.class, USER));
    }

    @Test
    void essayValidationAndBalanceRunBeforeAnyRowOrLlmCall() {
        assertCode(422, "ESSAY_EMPTY", () -> sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), "  "));
        assertCode(422, "ESSAY_TOO_SHORT", () -> sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(),
                "Too short."));
        assertCode(422, "ESSAY_TOO_LONG", () -> sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(),
                "word ".repeat(1001)));
        when(access.balance()).thenReturn(2L);
        assertCode(402, "INSUFFICIENT_POINTS", () -> sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY));

        assertEquals(0, count("lesson_writing_submissions"));
        verify(llm, never()).completeJson(any(), any());
        verify(access, never()).debit(any(), anyInt(), any(), any(), any());
    }

    @Test
    void anInvalidModelReplyFailsWithoutRetryingOrCharging() {
        llmReplies("not valid json");

        WritingSubmissionResult failed = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);
        assertEquals("FAILED", failed.status());
        assertEquals("INVALID_GRADE", failed.failureCode());

        assertEquals("FAILED", status());
        assertEquals("INVALID_GRADE", jdbc.queryForObject("SELECT failure_code FROM lesson_writing_submissions",
                String.class));
        verify(llm, times(1)).completeJson(any(), any());
        verify(access, never()).debit(any(), anyInt(), any(), any(), any());
    }

    @Test
    void llmFailureChargesNothingAndAResendGradesTheSameSubmission() {
        when(llm.completeJson(any(), any())).thenThrow(new LlmUnavailableException(500));
        UUID request = UUID.randomUUID();

        assertEquals("FAILED", sendEssay(USER, LESSON, ESSAY_BLOCK, request, ESSAY).status());
        assertEquals("FAILED", status());
        assertEquals("LLM_UNAVAILABLE", jdbc.queryForObject("SELECT failure_code FROM lesson_writing_submissions",
                String.class));
        verify(access, never()).debit(any(), anyInt(), any(), any(), any());

        reset(llm);
        when(llm.configured()).thenReturn(true);
        llmReplies(grade("5.5"));
        WritingSubmissionResult retried = sendEssay(USER, LESSON, ESSAY_BLOCK, request, ESSAY);
        assertEquals("GRADED", retried.status());
        assertFalse(retried.passed());
        assertNull(retried.sampleAnswer());
        assertEquals(1, count("lesson_writing_submissions"));
    }

    @Test
    void aRefusedDebitWithholdsTheGradeUntilAResendPays() {
        llmReplies(grade("7"));
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenThrow(new InsufficientPointsException());
        UUID request = UUID.randomUUID();

        // The grade is ready, but the learner's read cannot pay for it, so it stays withheld.
        UUID submission = sendEssay(USER, LESSON, ESSAY_BLOCK, request, ESSAY).submissionId();
        assertNotNull(submission);
        WritingSubmissionResult pending = getWritingSubmissionUseCase.execute(USER, submission);
        assertEquals("PAYMENT_PENDING", pending.status());
        assertEquals("INSUFFICIENT_POINTS", pending.code());
        assertNull(pending.overallBand());
        assertNull(pending.grade());
        LessonResult.Block block = essayBlock(getLessonUseCase.execute(USER, LESSON));
        assertEquals("PAYMENT_PENDING", block.latestSubmission().status());
        assertNull(block.latestSubmission().overallBand(), "a withheld grade does not leak through the lesson");
        assertEquals(0, count("kp_evidence WHERE source = 'lesson_writing'"));

        reset(access);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenThrow(new AccessUnavailableException(401));
        assertCode(503, "PAYMENT_UNAVAILABLE", () -> sendEssay(USER, LESSON, ESSAY_BLOCK, request, ESSAY));

        reset(access, llm);
        UUID ledger = UUID.randomUUID();
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenReturn(ledger);
        WritingSubmissionResult paid = sendEssay(USER, LESSON, ESSAY_BLOCK, request, ESSAY);
        assertEquals("GRADED", paid.status());
        assertEquals(new BigDecimal("7.0"), paid.overallBand());
        verifyNoInteractions(llm);
        verify(access, never()).balance();
        assertEquals(ledger, jdbc.queryForObject("SELECT debit_ledger_entry_id FROM lesson_writing_submissions",
                UUID.class));
        assertEquals(1, count("kp_evidence WHERE source = 'lesson_writing'"));
        // The essay evidence also reached the knowledge point's mastery profile.
        assertEquals(1, count("kp_mastery_profiles"));
    }

    @Test
    void onlyTheFirstGradedEssayOfAPromptIsEvidenceWhateverTheLaterOnesScore() {
        llmReplies(grade("5"), grade("6.5"), grade("8"));
        for (int i = 0; i < 3; i++) sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);

        assertEquals(List.of(false), jdbc.queryForList(
                "SELECT correct FROM kp_evidence WHERE source = 'lesson_writing' ORDER BY ordinal", Boolean.class));
        assertEquals(0, count("review_items"), "essays never insert reviews");
        LessonResult.Block block = essayBlock(getLessonUseCase.execute(USER, LESSON));
        assertEquals("Model essay", block.sampleAnswer());
        assertEquals(new BigDecimal("8.0"), block.latestSubmission().overallBand());
    }

    @Test
    void dailyLimitStopsGradingBeforeTheLlm() {
        jdbc.update("INSERT INTO llm_daily_usage (user_id, usage_date, kind, count) VALUES (?, ?, 'writing_grading', ?)",
                USER, LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")), writingSettings.dailyGradingLimit());

        assertEquals("DAILY_LIMIT_REACHED",
                sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY).failureCode());
        verify(llm, never()).completeJson(any(), any());
        assertEquals("FAILED", status());
    }

    @Test
    void lessonGatesWrongBlocksAndForeignRequestsAreRejected() {
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status) VALUES (?, ?, ?, ?, 'PENDING')",
                UUID.randomUUID(), USER, KP, LESSON);
        assertEquals("REVIEW_REQUIRED", assertThrows(LearningGateException.class,
                () -> sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY)).getCode());
        assertEquals(0, count("lesson_writing_submissions"));
        jdbc.update("DELETE FROM review_items");

        assertCode(409, "NOT_ESSAY_BLOCK", () -> sendEssay(USER, LESSON, EXERCISE_BLOCK, UUID.randomUUID(), ESSAY));

        llmReplies(grade("6"));
        UUID request = UUID.randomUUID();
        sendEssay(USER, LESSON, ESSAY_BLOCK, request, ESSAY);
        assertCode(409, "REQUEST_CONFLICT", () -> sendEssay(OTHER_USER, LESSON, ESSAY_BLOCK, request, ESSAY));
    }

    @Test
    void aStaleGradingNoLongerBlocksTheBlockButAFreshOneDoes() {
        UUID abandoned = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO lesson_writing_submissions (id, user_id, lesson_id, block_id, question_version_id,
                knowledge_point_ids, request_id, essay_text, word_count, prompt_snapshot, status, point_cost,
                grading_started_at, submitted_at)
                VALUES (?, ?, ?, ?, ?, ARRAY[]::uuid[], ?, 'x', 1, '{}'::jsonb, 'GRADING', 3,
                now() - interval '10 minutes', now() - interval '10 minutes')
                """, abandoned, USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), UUID.randomUUID());

        llmReplies(grade("6"));
        assertEquals("GRADED", sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY).status());
        assertEquals("GRADING_ABANDONED", jdbc.queryForObject(
                "SELECT failure_code FROM lesson_writing_submissions WHERE id = ?", String.class, abandoned));

        jdbc.update("UPDATE lesson_writing_submissions SET status = 'GRADING', grading_started_at = now() WHERE id = ?",
                abandoned);
        assertCode(409, "GRADING_IN_PROGRESS", () -> sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY));
    }

    @Test
    void whileOneEssayIsGradingAnotherOfTheSameBlockIsRefused() {
        llmReplies(grade("6"));
        WritingSubmissionResult first = submitLessonEssayUseCase.execute(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);
        assertEquals("GRADING", first.status(), "the request answers before the model is asked");
        verify(llm, never()).completeJson(any(), any());

        assertCode(409, "GRADING_IN_PROGRESS",
                () -> submitLessonEssayUseCase.execute(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY));
        assertEquals(1, writingGradingJob.gradeDue());
        assertEquals("GRADED", getWritingSubmissionUseCase.execute(USER, first.submissionId()).status());
        assertEquals(1, count("lesson_writing_submissions"));
        verify(access, times(1)).debit(any(), anyInt(), any(), anyString(), any());
    }

    @Test
    void anEssayLeftGradingByADeadJobIsGradedAgainThenGivenUp() {
        llmReplies(grade("6"));
        WritingSubmissionResult sent = submitLessonEssayUseCase.execute(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);
        // A job claimed it and died: its claim has expired.
        jdbc.update("UPDATE lesson_writing_submissions SET claimed_at = now() - interval '1 hour', grading_attempts = 1");
        assertEquals(1, writingGradingJob.gradeDue(), "an expired claim is taken again");
        assertEquals("GRADED", getWritingSubmissionUseCase.execute(USER, sent.submissionId()).status());

        WritingSubmissionResult stuck = submitLessonEssayUseCase.execute(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);
        jdbc.update("UPDATE lesson_writing_submissions SET claimed_at = now() - interval '1 hour', grading_attempts = 2 "
                + "WHERE id = ?", stuck.submissionId());
        assertEquals(0, writingGradingJob.gradeDue());
        WritingSubmissionResult givenUp = getWritingSubmissionUseCase.execute(USER, stuck.submissionId());
        assertEquals("FAILED", givenUp.status());
        assertEquals("GRADING_ABANDONED", givenUp.failureCode());
    }

    @Test
    void theEssayBlockKeepsTheLessonOpenUntilItIsGradedAndIsNeverAnsweredAsAnExercise() {
        var lesson = getLessonUseCase.execute(USER, LESSON);
        assertNull(essayBlock(lesson).latestSubmission());
        assertNull(essayBlock(lesson).sampleAnswer());
        var exercise = lesson.blocks().stream().filter(block -> "EXERCISE".equals(block.blockKind())).findFirst()
                .orElseThrow();
        var submitted = submitLessonExerciseUseCase.execute(USER, LESSON, EXERCISE_BLOCK, new com.ieltspath.learning.application.curriculum.command
                .SubmitExerciseCommand(UUID.randomUUID(), List.of(new com.ieltspath.learning.application.curriculum.command
                .SubmitExerciseCommand.Answer(exercise.questions().getFirst().questionVersionId(), "A"))));
        assertTrue(submitted.blockPassed());
        assertFalse(submitted.lessonCompleted(), "the essay block still has to be written and graded");
        assertCode(409, "ESSAY_BLOCK", () -> submitLessonExerciseUseCase.execute(USER, LESSON, ESSAY_BLOCK,
                new com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand(UUID.randomUUID(), List.of())));

        llmReplies(grade("5.0"));
        assertEquals("GRADED", sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY).status());
        assertEquals("COMPLETED", getLessonUseCase.execute(USER, LESSON).status(),
                "a graded essay finishes the lesson, passed or not");
    }

    @Test
    void aRevisionIsLinkedGradedAndChargedLikeAnyEssayAndTheHistoryShowsWhatChanged() {
        llmReplies(gradeWithError("5.5", "cool streets"), gradeWithError("6.5", "clean the air"));
        WritingSubmissionResult first = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(),
                ESSAY);
        UUID request = UUID.randomUUID();

        WritingSubmissionResult revised = sendRevision(USER, first.submissionId(), request,
                ESSAY + "Trees also lower noise. ");
        assertEquals("GRADED", revised.status());
        assertEquals(new BigDecimal("6.5"), revised.overallBand());
        assertEquals(first.submissionId(), jdbc.queryForObject(
                "SELECT previous_submission_id FROM lesson_writing_submissions WHERE id = ?", UUID.class,
                revised.submissionId()));
        assertEquals(2, jdbc.queryForObject("SELECT revision_no FROM lesson_writing_submissions WHERE id = ?",
                Integer.class, revised.submissionId()));
        verify(access, times(2)).debit(any(), anyInt(), any(), anyString(), any());
        // Only the first essay (5.5, not passed) is evidence; its revision passes the block but adds none.
        assertEquals(List.of(false), jdbc.queryForList("SELECT correct FROM kp_evidence "
                + "WHERE source = 'lesson_writing' ORDER BY ordinal", Boolean.class));

        // A resend of the same revision replays it and charges nothing more.
        clearInvocations(llm, access);
        assertEquals(revised, sendRevision(USER, first.submissionId(), request, ESSAY));
        verifyNoInteractions(llm, access);

        var history = getEssayHistoryUseCase.execute(USER, revised.submissionId());
        assertEquals(first.submissionId(), history.rootSubmissionId());
        assertEquals(List.of(1, 2), history.versions().stream().map(v -> v.revisionNo()).toList());
        assertNull(history.versions().getFirst().deltaOverall());
        assertEquals(0, new BigDecimal("1.0").compareTo(history.versions().get(1).deltaOverall()));
        assertEquals(0, new BigDecimal("1.0").compareTo(history.versions().get(1).criteria().getFirst().delta()));
        assertEquals(List.of("GRAMMAR"), history.versions().getFirst().errorCodes());
        assertEquals(history, getEssayHistoryUseCase.execute(USER, first.submissionId()));
        assertTrue(history.canRevise());
        assertEquals(3, history.nextRevisionNo());
        assertEquals(revised.submissionId(), history.reviseFromSubmissionId());
        assertEquals(404, assertThrows(LearningRequestException.class,
                () -> getEssayHistoryUseCase.execute(OTHER_USER, first.submissionId())).getStatus());

        // The report lists the answer events, so it shows each essay's version and how much its band moved from the
        // version it revised, even though only the first essay is mastery evidence (checked above).
        var essayEvidence = learnerReport.execute(USER).knowledgePoints().stream()
                .filter(point -> point.knowledgeId().equals(ESSAY_KP)).findFirst().orElseThrow().evidence().stream()
                .filter(entry -> "lesson_writing".equals(entry.source())).toList();
        assertEquals(2, essayEvidence.size());
        var newest = essayEvidence.getFirst();
        assertEquals(2, newest.revisionNo());
        assertEquals(0, new BigDecimal("1.0").compareTo(newest.revisionDelta()));
        var original = essayEvidence.get(1);
        assertEquals(1, original.revisionNo());
        assertNull(original.revisionDelta());
    }

    @Test
    void onlyTheNewestGradedEssayCanBeRevisedAndOnlyThreeTimes() {
        llmReplies(grade("5"), grade("5.5"), grade("6"), grade("6.5"), grade("7"));
        WritingSubmissionResult first = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(),
                ESSAY);
        WritingSubmissionResult second = sendRevision(USER, first.submissionId(),
                UUID.randomUUID(), ESSAY);

        assertCode(409, "REVISION_NOT_LATEST", () -> sendRevision(USER, first.submissionId(),
                UUID.randomUUID(), ESSAY));
        WritingSubmissionResult third = sendRevision(USER, second.submissionId(),
                UUID.randomUUID(), ESSAY);
        WritingSubmissionResult fourth = sendRevision(USER, third.submissionId(),
                UUID.randomUUID(), ESSAY);
        assertCode(409, "REVISION_LIMIT", () -> sendRevision(USER, fourth.submissionId(),
                UUID.randomUUID(), ESSAY));
        assertEquals(4, count("lesson_writing_submissions"));
        assertFalse(getEssayHistoryUseCase.execute(USER, first.submissionId()).canRevise());
    }

    @Test
    void aRevisionNeedsAGradedEssayOfTheLearnerThatIsNotAPracticeEssay() {
        assertCode(404, "NOT_FOUND", () -> sendRevision(USER, UUID.randomUUID(),
                UUID.randomUUID(), ESSAY));
        llmReplies(grade("6"));
        WritingSubmissionResult first = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(),
                ESSAY);
        assertCode(404, "NOT_FOUND", () -> sendRevision(OTHER_USER, first.submissionId(),
                UUID.randomUUID(), ESSAY));

        when(llm.completeJson(any(), any())).thenThrow(new LlmUnavailableException(500));
        UUID failedRequest = UUID.randomUUID();
        assertEquals("FAILED", sendRevision(USER, first.submissionId(), failedRequest, ESSAY).status());
        // A failed revision does not stop the learner from trying again with a new request.
        reset(llm);
        when(llm.configured()).thenReturn(true);
        llmReplies(grade("6.5"));
        assertEquals("GRADED", sendRevision(USER, first.submissionId(), UUID.randomUUID(), ESSAY)
                .status());
        assertEquals(1, count("lesson_writing_submissions WHERE status = 'FAILED'"));
    }

    @Test
    void anEssayRecordsEachCriterionOnItsOwnKnowledgePointAndDropsPointsOutsideTheCatalog() {
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithCriterionPoints("TASK_2"));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP), kp(ESSAY_KP), kp(TR_KP), kp(CC_KP), kp(LR_KP)),
                LearningSkill.WRITING, true)));
        topics.execute(USER);
        llmReplies(gradeWithBands("7.0", "5.5", "6.5", "6.0"));

        WritingSubmissionResult result = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(),
                ESSAY);

        boolean passed = Boolean.TRUE.equals(result.passed());
        Map<UUID, Boolean> recorded = new HashMap<>();
        jdbc.queryForList("SELECT kp_id, correct FROM kp_evidence WHERE source = 'lesson_writing'")
                .forEach(row -> recorded.put((UUID) row.get("kp_id"), (Boolean) row.get("correct")));
        // GRA_KP is not in the learner's catalog, so its evidence is dropped as any unknown point is.
        assertEquals(Map.of(ESSAY_KP, passed, TR_KP, true, CC_KP, false, LR_KP, true), recorded);
        assertEquals("GRAMMAR", jdbc.queryForObject("SELECT error_code FROM question_attempt_events "
                + "WHERE source_reference_id = ?", String.class, result.submissionId()));
    }

    private void catalogWithTheQuestionPoint() {
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithCriterionPoints("TASK_2"));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP), kp(TR_KP), kp(CC_KP), kp(LR_KP),
                new LearningContentClient.KnowledgePoint(ESSAY_KP, "TR_W_OPINION", "Opinion", "PROCEDURE", "WRITING",
                        "State a clear opinion", true)), LearningSkill.WRITING, true)));
        topics.execute(USER);
    }

    @Test
    void aQuestionPointJudgedFailIsRecordedWrongWhateverTheEssayPassMark() {
        catalogWithTheQuestionPoint();
        llmReplies(gradeWithBands("7.0", "7.0", "7.0", "7.0")
                .replace("\"focus\":[]", "\"focus\":[],\"judgments\":[{\"code\":\"TR_W_OPINION\","
                + "\"judgment\":\"FAIL\",\"excerpt\":\"because trees cool streets\",\"reason\":\"Nêu rõ quan điểm.\"}]"));

        WritingSubmissionResult result = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);

        assertTrue(result.passed(), "the essay passes, yet the point it was judged on is wrong");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE source = 'lesson_writing' "
                + "AND kp_id = ? AND correct = false", Integer.class, ESSAY_KP));
        var studyPoint = result.grade().studyPoints().stream()
                .filter(point -> WritingGrade.StudyPoint.KNOWLEDGE_POINT.equals(point.kind())).findFirst().orElseThrow();
        assertEquals("because trees cool streets", studyPoint.excerpt());
        assertEquals(ESSAY_KP, studyPoint.practiceKnowledgePointId());
        assertNull(studyPoint.criterionCode());
        var restored = getWritingSubmissionUseCase.execute(USER, result.submissionId());
        assertEquals(result.grade().taskKnowledgePointJudgments(), restored.grade().taskKnowledgePointJudgments());
        assertEquals(1, restored.grade().taskKnowledgePointJudgments().size());
        verify(llm, times(1)).completeJson(any(), any());
    }

    @Test
    void aQuestionPointJudgedPassIsRecordedRightEvenWhenTheEssayFailed() {
        catalogWithTheQuestionPoint();
        llmReplies(gradeWithBands("4.0", "4.0", "4.0", "4.0")
                .replace("\"focus\":[]", "\"focus\":[],\"judgments\":[{\"code\":\"TR_W_OPINION\","
                + "\"judgment\":\"PASS\",\"excerpt\":\"because trees cool streets\",\"reason\":\"Có quan điểm.\"}]"));

        WritingSubmissionResult result = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);

        assertFalse(result.passed());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE source = 'lesson_writing' "
                + "AND kp_id = ? AND correct = true", Integer.class, ESSAY_KP));
    }

    @Test
    void aQuestionPointTheModelCouldNotAssessTakesTheResultOfTheWholeEssay() {
        catalogWithTheQuestionPoint();
        llmReplies(gradeWithBands("7.0", "7.0", "7.0", "7.0")
                .replace("\"focus\":[]", "\"focus\":[],\"judgments\":[{\"code\":\"TR_W_OPINION\","
                + "\"judgment\":\"NOT_ASSESSED\",\"excerpt\":\"\",\"reason\":\"Chưa đủ dữ liệu.\"}]"));

        WritingSubmissionResult result = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);

        assertTrue(result.passed());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE source = 'lesson_writing' "
                + "AND kp_id = ? AND correct = true", Integer.class, ESSAY_KP));
    }

    @Test
    void aGradedEssayCarriesStudyPointsFromWeakCriteriaAndTheModelFocus() {
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithCriterionPoints("TASK_2"));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP), kp(ESSAY_KP),
                new LearningContentClient.KnowledgePoint(CC_KP, "DEMO_WRITING_CRITERION_CC", "Mạch lạc và liên kết (CC)",
                        "PROCEDURE", "WRITING", "Nối câu bằng từ nối đúng chức năng.", true),
                new LearningContentClient.KnowledgePoint(GRA_KP, "DEMO_WRITING_CRITERION_GRA", "Ngữ pháp đa dạng và chính xác (GRA)",
                        "CONCEPT", "WRITING", "Kết hợp câu đơn và câu phức.", true)), LearningSkill.WRITING, true)));
        topics.execute(USER);
        llmReplies(gradeWithFocus("7.0", "5.5", "6.5", "5.0"));

        WritingSubmissionResult result = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);
        var points = result.grade().studyPoints();
        assertEquals(List.of("CRITERION", "CRITERION", "AI"), points.stream().map(p -> p.kind()).toList());
        assertEquals(GRA_KP, points.getFirst().knowledgePointId());
        assertEquals(new BigDecimal("5.0"), points.getFirst().band());
        assertEquals("Ngữ pháp đa dạng và chính xác (GRA)", points.getFirst().name());
        assertEquals(CC_KP, points.get(1).knowledgePointId());
        assertEquals("Mạch lạc và liên kết (CC)", points.get(1).name());
        assertEquals("Cohesive Devices", points.get(2).title());

        clearInvocations(content);
        assertEquals(points, getWritingSubmissionUseCase.execute(USER, result.submissionId()).grade().studyPoints());
        jdbc.update("UPDATE lesson_writing_submissions SET result = result::jsonb - 'studyPoints' WHERE id = ?",
                result.submissionId());
        assertTrue(getWritingSubmissionUseCase.execute(USER, result.submissionId()).grade().studyPoints().isEmpty());
        verifyNoInteractions(content);
    }

    @Test
    void lessonEvidenceCreatesOptionalCriterionReviewsWhileRevisionsDoNot() {
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithCriterionPoints("TASK_2"));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP), kp(ESSAY_KP), kp(TR_KP), kp(CC_KP), kp(LR_KP), kp(GRA_KP)),
                LearningSkill.WRITING, true)));
        when(content.shortWritingAvailability(anyList(), anyList())).thenReturn(Map.of(LR_KP, 3, GRA_KP, 3));
        topics.execute(USER);
        llmReplies(gradeWithBands("6.0", "6.0", "5.0", "4.5"));
        UUID requestId = UUID.randomUUID();

        var original = sendEssay(USER, LESSON, ESSAY_BLOCK, requestId, ESSAY);
        var rows = jdbc.queryForList("SELECT knowledge_point_id, blocking, trigger_kind, skill, lesson_id FROM review_items WHERE user_id=?", USER);
        assertEquals(2, rows.size());
        assertEquals(java.util.Set.of(LR_KP, GRA_KP), rows.stream().map(row -> row.get("knowledge_point_id")).collect(java.util.stream.Collectors.toSet()));
        assertTrue(rows.stream().allMatch(row -> Boolean.FALSE.equals(row.get("blocking"))
                && "WRITING_CRITERION".equals(row.get("trigger_kind")) && "WRITING".equals(row.get("skill"))
                && LESSON.equals(row.get("lesson_id"))));
        assertEquals(original.submissionId(), jdbc.queryForObject("SELECT DISTINCT source_submission_id FROM review_items "
                + "WHERE user_id=?", UUID.class, USER), "each review records the essay whose AI grade raised it");
        sendEssay(USER, LESSON, ESSAY_BLOCK, requestId, ESSAY);
        assertEquals(2, count("review_items"));

        jdbc.update("DELETE FROM review_items WHERE user_id=?", USER);
        clearInvocations(content);
        var revision = sendRevision(USER, original.submissionId(), UUID.randomUUID(), ESSAY);
        assertEquals("GRADED", revision.status());
        assertEquals(0, count("review_items"));
        verify(content, never()).shortWritingAvailability(anyList(), anyList());
    }

    @Test
    void aWeakCriterionReviewsThePointOfItsMostFrequentErrorAndStillFindsItsReview() {
        UUID wordsKp = UUID.randomUUID();
        when(content.activeErrorTypes("WRITING")).thenReturn(List.of(new LearningContentClient.ErrorType("WORD_CHOICE",
                "Word choice", "VOCABULARY", 2, "Choose the precise word", wordsKp)));
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithCriterionPoints("TASK_2"));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP), kp(ESSAY_KP), kp(TR_KP), kp(CC_KP), kp(LR_KP), kp(GRA_KP),
                new LearningContentClient.KnowledgePoint(wordsKp, "W70_LEXICAL_PRECISION", "Lexical precision",
                        "PROCEDURE", "WRITING", "Choose precise words", true)), LearningSkill.WRITING, true)));
        when(content.shortWritingAvailability(anyList(), anyList())).thenReturn(Map.of(LR_KP, 3, wordsKp, 3));
        topics.execute(USER);
        llmReplies(gradeWithBands("6.0", "6.0", "5.0", "6.0").replace("\"corrections\":[{\"excerpt\":\"Cities should plant more trees\","
                + "\"suggestion\":\"fix\",\"errorCode\":\"GRAMMAR\"}]", "\"corrections\":[{\"excerpt\":\"Cities should plant more trees\","
                + "\"suggestion\":\"fix\",\"errorCode\":\"WORD_CHOICE\"},{\"excerpt\":\"because trees cool streets\","
                + "\"suggestion\":\"fix\",\"errorCode\":\"WORD_CHOICE\"}]"));

        var essay = sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);

        var review = jdbc.queryForMap("SELECT knowledge_point_id, criterion_knowledge_point_id, blocking FROM review_items "
                + "WHERE user_id = ?", USER);
        assertEquals(wordsKp, review.get("knowledge_point_id"), "the review practises the error's point");
        assertEquals(LR_KP, review.get("criterion_knowledge_point_id"), "and still knows the criterion it came from");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id = ? AND kp_id = ?",
                Integer.class, USER, LR_KP), "the criterion's band is still its own evidence");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id = ? AND kp_id = ?",
                Integer.class, USER, wordsKp));

        // An examiner finding the same criterion weak makes the waiting review blocking; one finding it fine closes it.
        reviewItems.promoteCriterionReviewsToBlocking(USER, java.util.Set.of(LR_KP), UUID.randomUUID());
        assertEquals(Boolean.TRUE, jdbc.queryForObject("SELECT blocking FROM review_items WHERE user_id = ?", Boolean.class, USER));
        jdbc.update("UPDATE review_items SET blocking = FALSE WHERE user_id = ?", USER);
        reviewItems.closeOptionalCriterionReviews(USER, java.util.Set.of(LR_KP));
        assertEquals("DONE", jdbc.queryForObject("SELECT status FROM review_items WHERE user_id = ?", String.class, USER));
        assertNotNull(essay.submissionId());
    }

    @Test
    void aSecondEssayOnTheSamePromptWithTheSameWeakCriterionAddsNoSecondReviewForIt() {
        UUID wordsKp = UUID.randomUUID(), otherKp = UUID.randomUUID();
        when(content.activeErrorTypes("WRITING")).thenReturn(List.of(
                new LearningContentClient.ErrorType("WORD_CHOICE", "Word choice", "VOCABULARY", 2, "Choose", wordsKp),
                new LearningContentClient.ErrorType("REPETITION", "Repetition", "VOCABULARY", 2, "Vary", otherKp)));
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithCriterionPoints("TASK_2"));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP), kp(ESSAY_KP), kp(TR_KP), kp(CC_KP), kp(LR_KP), kp(GRA_KP),
                new LearningContentClient.KnowledgePoint(wordsKp, "W70_LEXICAL_PRECISION", "Lexical precision",
                        "PROCEDURE", "WRITING", "d", true),
                new LearningContentClient.KnowledgePoint(otherKp, "V55_PARAPHRASE_WORDS", "Paraphrase",
                        "PROCEDURE", "WRITING", "d", true)), LearningSkill.WRITING, true)));
        when(content.shortWritingAvailability(anyList(), anyList())).thenReturn(Map.of(LR_KP, 3, wordsKp, 3, otherKp, 3));
        topics.execute(USER);
        String first = gradeWithBands("6.0", "6.0", "5.0", "6.0").replace("\"errorCode\":\"GRAMMAR\"", "\"errorCode\":\"WORD_CHOICE\"");
        String second = gradeWithBands("6.0", "6.0", "5.0", "6.0").replace("\"errorCode\":\"GRAMMAR\"", "\"errorCode\":\"REPETITION\"");
        llmReplies(first, second);

        sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);
        sendEssay(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY);

        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id = ? AND status = 'PENDING'",
                Integer.class, USER), "one waiting review per criterion");
    }

    private static String gradeWithFocus(String tr, String cc, String lr, String gra) {
        return gradeWithBands(tr, cc, lr, gra).replace("\"focus\":[]",
                "\"focus\":[\"Cohesive Devices: Dùng từ nối tự nhiên\"]");
    }

    private static String gradeWithBands(String tr, String cc, String lr, String gra) {
        return "{\"criteria\":[" + bandJson("TR", tr) + "," + bandJson("CC", cc) + "," + bandJson("LR", lr) + ","
                + bandJson("GRA", gra) + "],\"corrections\":[{\"excerpt\":\"Cities should plant more trees\","
                + "\"suggestion\":\"fix\",\"errorCode\":\"GRAMMAR\"}],\"summary\":\"ok\",\"focus\":[]}";
    }

    private static String bandJson(String code, String band) {
        return "{\"code\":\"%s\",\"band\":%s,\"comment\":\"i\"}".formatted(code, band);
    }

    private static LearningContentClient.Rubric rubricWithCriterionPoints(String task) {
        var descriptor = new LearningContentClient.RubricBandDescriptor(new BigDecimal("6.0"), "Band six.");
        Map<String, UUID> points = Map.of("TR", TR_KP, "CC", CC_KP, "LR", LR_KP, "GRA", GRA_KP);
        var criteria = (task.equals("TASK_1") ? List.of("TA", "CC", "LR", "GRA") : List.of("TR", "CC", "LR", "GRA"))
                .stream().map(code -> new LearningContentClient.RubricCriterion(code, code, "Description", 1,
                        List.of(descriptor), points.get(code))).toList();
        return new LearningContentClient.Rubric("IELTS_WRITING", task, 1, "source", criteria, List.of());
    }

    private static String gradeWithError(String band, String excerpt) {
        String criteria = String.join(",", List.of("TR", "CC", "LR", "GRA").stream()
                .map(code -> "{\"code\":\"%s\",\"band\":%s,\"comment\":\"i\"}".formatted(code, band)).toList());
        return "{\"criteria\":[" + criteria + "],\"corrections\":[{\"excerpt\":\"" + excerpt
                + "\",\"suggestion\":\"fix\",\"errorCode\":\"GRAMMAR\"}],\"summary\":\"ok\",\"focus\":[]}";
    }

    /**
     * What the web does: send the essay, let the grading job run, then read the submission, which also settles a grade
     * whose points are owed. A send that is refused, or that finds the essay already graded, is returned as it is.
     */
    private WritingSubmissionResult sendEssay(UUID user, UUID lesson, UUID block, UUID request, String essay) {
        return graded(user, submitLessonEssayUseCase.execute(user, lesson, block, request, essay));
    }

    private WritingSubmissionResult sendRevision(UUID user, UUID submission, UUID request, String essay) {
        return graded(user, submitEssayRevisionUseCase.execute(user, submission, request, essay));
    }

    private WritingSubmissionResult graded(UUID user, WritingSubmissionResult sent) {
        if (!"GRADING".equals(sent.status())) return sent;
        writingGradingJob.gradeDue();
        return getWritingSubmissionUseCase.execute(user, sent.submissionId());
    }

    private void llmReplies(String first, String... rest) {
        when(llm.completeJson(any(), any())).thenReturn(first, rest);
    }

    private static String grade(String band) {
        String criteria = String.join(",", List.of("TR", "CC", "LR", "GRA").stream()
                .map(code -> "{\"code\":\"%s\",\"band\":%s,\"comment\":\"i\"}"
                        .formatted(code, band)).toList());
        return "{\"criteria\":[" + criteria + "],\"corrections\":[],\"summary\":\"ok\",\"focus\":[]}";
    }

    private static LearningContentClient.Rubric testRubric(String task) {
        var descriptor = new LearningContentClient.RubricBandDescriptor(new BigDecimal("6.0"), "Band six.");
        var criteria = (task.equals("TASK_1") ? List.of("TA", "CC", "LR", "GRA") : List.of("TR", "CC", "LR", "GRA"))
                .stream().map(code -> new LearningContentClient.RubricCriterion(code, code, "Description", 1,
                        List.of(descriptor))).toList();
        return new LearningContentClient.Rubric("IELTS_WRITING", task, 1, "source", criteria, List.of());
    }

    private static LearningContentClient.KnowledgePoint kp(UUID id) {
        return new LearningContentClient.KnowledgePoint(id, "KP", "Knowledge point", "PROCEDURE", "WRITING", null,
                false);
    }

    private static LessonResult.Block essayBlock(LessonResult lesson) {
        return lesson.blocks().stream().filter(block -> "ESSAY".equals(block.blockKind())).findFirst().orElseThrow();
    }

    private static LearningRequestException assertCode(int status, String code,
                                                       org.junit.jupiter.api.function.Executable call) {
        LearningRequestException exception = assertThrows(LearningRequestException.class, call);
        assertEquals(status, exception.getStatus());
        assertEquals(code, exception.getCode());
        return exception;
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM lesson_writing_submissions", String.class);
    }

    private int count(String tableAndFilter) {
        return jdbc.queryForObject("SELECT count(*) FROM " + tableAndFilter, Integer.class);
    }
}
