package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.curriculum.result.LessonResult;
import com.ieltspath.learning.application.curriculum.usecase.GetLessonUseCase;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LlmClient;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.application.writing.result.WritingProgressResult;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import com.ieltspath.learning.infrastructure.persistence.LearningContentClientTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A short writing prompt through the whole lesson essay flow on real PostgreSQL: word rules from the prompt, a checklist
 * grade with no band, the normal fee, evidence only for the first essay and only for the points that were assessed.
 * Content, Access and the LLM are stubs.
 */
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
class SubmitLessonShortWritingTest {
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
    private static final UUID TOPIC = UUID.randomUUID();
    private static final UUID LESSON = UUID.randomUUID();
    private static final UUID EXERCISE_BLOCK = UUID.randomUUID();
    private static final UUID SHORT_BLOCK = UUID.randomUUID();
    private static final UUID KP = UUID.randomUUID();
    private static final UUID OVERVIEW_KP = UUID.randomUUID();
    private static final UUID DATA_KP = UUID.randomUUID();
    private static final UUID QUESTION = UUID.randomUUID();
    private static final UUID VERSION = UUID.randomUUID();
    private static final String ANSWER = "The chart shows that sales rose sharply. Overall, tea sold better than coffee in every year.";

    @Autowired JdbcTemplate jdbc;
    @Autowired SubmitLessonEssayUseCase submitLessonEssayUseCase;
    @Autowired SubmitEssayRevisionUseCase submitEssayRevisionUseCase;
    @Autowired GetWritingSubmissionUseCase getWritingSubmissionUseCase;
    @Autowired GetWritingProgressUseCase getWritingProgressUseCase;
    @Autowired GetLessonUseCase getLessonUseCase;
    @Autowired HumanReviewUseCase humanReviewUseCase;
    @Autowired RefreshLearningTopicsUseCase topics;
    @Autowired com.ieltspath.learning.infrastructure.scheduler.WritingGradingJob writingGradingJob;
    @MockitoBean LearningContentClient content;
    @MockitoBean AccessClient access;
    @MockitoBean LlmClient llm;
    @MockitoBean HumanReviewClient humanReviews;

    @BeforeEach
    void seed() {
        jdbc.execute("""
                TRUNCATE writing_counted_prompts, review_theory_checks, diagnostic_probes, diagnostic_sessions, review_sets,
                review_items, lesson_exercise_submissions, kp_evidence, lesson_progress, topic_progress,
                knowledge_point_catalog, topic_test_assignments, assessment_result_versions, human_review_outcomes,
                human_review_requests, writing_grading_requests, lesson_writing_submissions, llm_daily_usage, kp_mastery_profiles,
                question_attempt_events RESTART IDENTITY
                """);
        reset(content, access, llm, humanReviews);
        LearningContentClientTestSupport.stubLessonAccessSummaries(content);
        when(content.activeErrorTypes("WRITING")).thenReturn(List.of(new LearningContentClient.ErrorType("GRAMMAR",
                "Grammar", "GRAMMAR", 1, "Fix grammar")));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP, "KP"), kp(OVERVIEW_KP, "W_OVERVIEW"), kp(DATA_KP, "W_DATA")),
                LearningSkill.WRITING, true)));
        when(content.getTopicLessons(TOPIC)).thenReturn(List.of(new LearningContentClient.LessonSummary(LESSON, TOPIC,
                "L4", "Short writing lesson", null, 1, List.of(KP, OVERVIEW_KP, DATA_KP), List.of(EXERCISE_BLOCK))));
        stubLesson();
        when(llm.configured()).thenReturn(true);
        when(access.balance()).thenReturn(60L);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenAnswer(invocation -> UUID.randomUUID());
        topics.execute(USER);
    }

    @Test
    void aFirstShortAnswerIsGradedWithoutABandAndCountsPerKnowledgePoint() {
        llmReplies(reply("PASS", "PASS", "FAIL"));

        WritingSubmissionResult result = sendAnswer(ANSWER);

        assertEquals("GRADED", result.status());
        assertEquals("SHORT", result.task());
        assertNull(result.overallBand());
        assertFalse(result.passed(), "a failed item means the answer has not passed");
        assertEquals(3, result.pointsCharged());
        assertTrue(result.countsForMastery());
        assertEquals(List.of("OV_TREND", "OV_COMPARE", "DATA_FIG"),
                result.grade().checklist().stream().map(WritingGrade.ChecklistJudgment::code).toList());
        assertEquals("Sales rose sharply.", result.grade().rewrite());
        assertEquals("SHORT_CHECKLIST@1+tplshort-v1", jdbc.queryForObject(
                "SELECT prompt_version FROM lesson_writing_submissions", String.class));
        assertNull(jdbc.queryForObject("SELECT overall_band FROM lesson_writing_submissions", BigDecimal.class));
        assertEquals(Map.of(OVERVIEW_KP, true, DATA_KP, false), evidence());
        assertEquals(VERSION, jdbc.queryForObject("SELECT question_version_id FROM kp_evidence "
                + "WHERE source = 'lesson_writing' LIMIT 1", UUID.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM question_attempt_events "
                + "WHERE first_submission", Integer.class));
        verify(content, never()).getActiveRubric(any());
        verify(access).debit(eq(USER), eq(3), eq(result.submissionId()), anyString(), any());
    }

    @Test
    void anAnswerWithARequiredItemThatWasNotAssessedHasNotPassed() {
        llmReplies(reply("PASS", "PASS", "NOT_ASSESSED"));

        WritingSubmissionResult result = sendAnswer(ANSWER);

        assertFalse(result.passed());
        assertEquals(Map.of(OVERVIEW_KP, true), evidence(), "the point that was not assessed gets no evidence");
    }

    @Test
    void aRevisionAndALaterAnswerAreGradedAndChargedAsUsualButCountForNothing() {
        llmReplies(reply("PASS", "FAIL", "PASS"), reply("PASS", "PASS", "PASS"), reply("FAIL", "FAIL", "FAIL"));
        WritingSubmissionResult first = sendAnswer(ANSWER);
        Map<UUID, Boolean> countedEvidence = evidence();

        WritingSubmissionResult revised = graded(submitEssayRevisionUseCase.execute(USER, first.submissionId(),
                UUID.randomUUID(), ANSWER + " Coffee fell."));
        WritingSubmissionResult later = sendAnswer(ANSWER + " Tea rose.");

        assertEquals(Map.of(OVERVIEW_KP, false, DATA_KP, true), countedEvidence);
        assertEquals("GRADED", revised.status());
        assertTrue(revised.passed(), "it is graded and commented as usual");
        assertFalse(revised.countsForMastery());
        assertEquals("GRADED", later.status());
        assertFalse(later.countsForMastery());
        assertEquals(3, revised.pointsCharged());
        assertEquals(3, later.pointsCharged());
        assertEquals(countedEvidence, evidence(), "the first answer stays the only evidence");
        verify(access, times(3)).debit(eq(USER), eq(3), any(), anyString(), any());
        assertTrue(getWritingSubmissionUseCase.execute(USER, first.submissionId()).countsForMastery(),
                "the first answer still holds the prompt");
    }

    @Test
    void anAnswerWaitingForItsDebitStopsASecondOneUntilItIsPaid() {
        llmReplies(reply("PASS", "PASS", "PASS"));
        when(access.debit(any(), anyInt(), any(), anyString(), any()))
                .thenThrow(new com.ieltspath.learning.application.shared.exception.AccessUnavailableException(null));
        WritingSubmissionResult waiting = graded(send(UUID.randomUUID(), ANSWER));
        assertEquals("PAYMENT_PENDING", waiting.status());

        assertEquals("ESSAY_PAYMENT_PENDING", codeOf(() -> send(UUID.randomUUID(), ANSWER + " Coffee fell.")));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM lesson_writing_submissions", Integer.class));

        reset(access);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenAnswer(invocation -> UUID.randomUUID());
        assertEquals("GRADED", getWritingSubmissionUseCase.execute(USER, waiting.submissionId()).status());
    }

    @Test
    void theWordRulesComeFromThePromptAfterItIsKnown() {
        assertEquals("ESSAY_TOO_SHORT", codeOf(() -> send(UUID.randomUUID(), "Five words are not enough.")));
        assertEquals("ESSAY_TOO_LONG", codeOf(() -> send(UUID.randomUUID(), "word ".repeat(61))));
        assertEquals("ESSAY_TOO_LONG", codeOf(() -> send(UUID.randomUUID(), "x".repeat(60 * 15 + 1))));
        assertEquals("ESSAY_EMPTY", codeOf(() -> send(UUID.randomUUID(), "   ")));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM lesson_writing_submissions", Integer.class));
        verify(llm, never()).completeJson(any(), any());
        verify(access, never()).debit(any(), anyInt(), any(), any(), any());

        llmReplies(reply("PASS", "PASS", "PASS"));
        WritingSubmissionResult accepted = graded(send(UUID.randomUUID(), "word ".repeat(10).trim()));
        assertEquals("GRADED", accepted.status());
        assertEquals(10, accepted.wordCount(), "the global 50-word minimum does not apply to a short answer");
    }

    @Test
    void aReplyThatCannotBeUsedFailsWithoutChargingAndHoldsNothing() {
        llmReplies("not json");

        WritingSubmissionResult failed = graded(send(UUID.randomUUID(), ANSWER));

        assertEquals("FAILED", failed.status());
        assertEquals("INVALID_GRADE", failed.failureCode());
        verify(access, never()).debit(any(), anyInt(), any(), any(), any());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM writing_counted_prompts", Integer.class));
    }

    @Test
    void aGradedRowWithoutABandIsOnlyAllowedForAShortAnswer() {
        llmReplies(reply("PASS", "PASS", "PASS"));
        sendAnswer(ANSWER);

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE lesson_writing_submissions SET prompt_snapshot = jsonb_set(prompt_snapshot, '{task}', '\"TASK_2\"')"));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE lesson_writing_submissions SET prompt_snapshot = prompt_snapshot - 'task'"),
                "a graded row whose snapshot names no task is still held to the band rule");
        assertEquals("SHORT", jdbc.queryForObject("SELECT prompt_snapshot->>'task' FROM lesson_writing_submissions",
                String.class));
    }

    @Test
    void anExaminerReviewOfAShortAnswerAsksForItsChecklistAndReadsNoRubric() {
        llmReplies(reply("PASS", "PASS", "PASS"));
        WritingSubmissionResult result = sendAnswer(ANSWER);
        UUID review = UUID.randomUUID();
        UUID chosen = UUID.randomUUID();
        when(humanReviews.consumeCredit(result.submissionId())).thenReturn(new HumanReviewClient.CreditCharge(1, true));
        when(humanReviews.createReview(any())).thenReturn(review);

        assertEquals(review, humanReviewUseCase.request(USER, result.submissionId(), chosen));

        ArgumentCaptor<HumanReviewClient.CreateReview> sent = ArgumentCaptor.forClass(HumanReviewClient.CreateReview.class);
        verify(humanReviews).createReview(sent.capture());
        assertEquals("SHORT", sent.getValue().task());
        assertNull(sent.getValue().rubricCode());
        assertEquals(List.of("OV_TREND", "OV_COMPARE", "DATA_FIG"),
                sent.getValue().checklist().stream().map(HumanReviewClient.ChecklistItem::code).toList());
        assertEquals(chosen, sent.getValue().examinerId());
        verify(content, never()).getActiveRubric(any());
    }

    @Test
    void writingProgressNeverListsAShortAnswer() {
        llmReplies(reply("PASS", "PASS", "PASS"));
        sendAnswer(ANSWER);

        WritingProgressResult progress = getWritingProgressUseCase.execute(USER, null, null);

        assertEquals(List.of("TASK_1", "TASK_2"), progress.tasks().stream()
                .map(WritingProgressResult.TaskProgress::task).toList());
        assertTrue(progress.tasks().stream().allMatch(task -> task.points().isEmpty()));
        assertEquals("INVALID_TASK", assertThrows(LearningRequestException.class,
                () -> getWritingProgressUseCase.execute(USER, "SHORT", null)).getCode());
    }

    @Test
    void theLessonShowsTheFormatTheWordRangeAndTheChecklistCriteriaButNotTheKnowledgePoints() {
        LessonResult.EssayQuestion question = getLessonUseCase.execute(USER, LESSON).blocks().stream()
                .filter(block -> "ESSAY".equals(block.blockKind())).findFirst().orElseThrow().essay();

        assertEquals("SHORT", question.task());
        assertEquals("PARAGRAPH", question.format());
        assertEquals(10, question.minWords());
        assertEquals(60, question.maxWords());
        assertNull(question.passBand());
        assertEquals(List.of("OV_TREND", "OV_COMPARE", "DATA_FIG"),
                question.checklist().stream().map(LessonResult.ChecklistCriterion::code).toList());
        assertEquals("States the main trend", question.checklist().getFirst().criterion());
    }

    private void stubLesson() {
        var exercise = new LearningContentClient.Block(EXERCISE_BLOCK, "EXERCISE", 1, null, null, null,
                List.of(new LearningContentClient.Question(UUID.randomUUID(), 1, "Pick A",
                        List.of(new LearningContentClient.Option("A", "a", 1), new LearningContentClient.Option("B", "b", 2)),
                        Map.of("type", "CHOICE", "correct", "A"), null, List.of(KP))), "EXERCISE");
        Map<String, Object> spec = new HashMap<>();
        spec.put("type", "ESSAY");
        spec.put("task", "SHORT");
        spec.put("format", "PARAGRAPH");
        spec.put("minWords", 10);
        spec.put("maxWords", 60);
        spec.put("chartFacts", "Tea 40, coffee 30.");
        spec.put("checklist", List.of(
                Map.of("code", "OV_TREND", "knowledgePointCode", "W_OVERVIEW", "knowledgePointId", OVERVIEW_KP.toString(),
                        "criterion", "States the main trend"),
                Map.of("code", "OV_COMPARE", "knowledgePointCode", "W_OVERVIEW", "knowledgePointId", OVERVIEW_KP.toString(),
                        "criterion", "Compares two groups"),
                Map.of("code", "DATA_FIG", "knowledgePointCode", "W_DATA", "knowledgePointId", DATA_KP.toString(),
                        "criterion", "Reports a figure correctly")));
        var essay = new LearningContentClient.Block(SHORT_BLOCK, "EXERCISE", 2, null, null, null,
                List.of(new LearningContentClient.Question(VERSION, 1, "Describe the main trend in the chart.", null, spec,
                        "Model answer", List.of(OVERVIEW_KP, DATA_KP), null, null, QUESTION)), "ESSAY");
        when(content.getLesson(LESSON)).thenReturn(new LearningContentClient.Lesson(LESSON, TOPIC, "L4",
                "Short writing lesson", null, 1, List.of(KP, OVERVIEW_KP, DATA_KP), List.of(exercise, essay)));
    }

    /** What the web does: send the answer, let the grading job run, then read the submission to settle it. */
    private WritingSubmissionResult sendAnswer(String text) {
        return graded(send(UUID.randomUUID(), text));
    }

    private WritingSubmissionResult send(UUID request, String text) {
        return submitLessonEssayUseCase.execute(USER, LESSON, SHORT_BLOCK, request, text);
    }

    private WritingSubmissionResult graded(WritingSubmissionResult sent) {
        if (!"GRADING".equals(sent.status())) return sent;
        writingGradingJob.gradeDue();
        return getWritingSubmissionUseCase.execute(USER, sent.submissionId());
    }

    private static String codeOf(Runnable action) {
        return assertThrows(LearningRequestException.class, action::run).getCode();
    }

    private Map<UUID, Boolean> evidence() {
        Map<UUID, Boolean> byPoint = new HashMap<>();
        jdbc.queryForList("SELECT kp_id, correct FROM kp_evidence WHERE source = 'lesson_writing'")
                .forEach(row -> byPoint.put((UUID) row.get("kp_id"), (Boolean) row.get("correct")));
        return byPoint;
    }

    private void llmReplies(String first, String... rest) {
        when(llm.completeJson(any(), any())).thenReturn(first, rest);
    }

    /** One checklist reply: the judgment of OV_TREND, OV_COMPARE and DATA_FIG, each quoting its own words. */
    private static String reply(String trend, String compare, String figure) {
        return "{\"judgments\":[" + judgment("OV_TREND", trend, "sales rose sharply") + ","
                + judgment("OV_COMPARE", compare, "tea sold better than coffee") + ","
                + judgment("DATA_FIG", figure, "Overall, tea sold better") + "],"
                + "\"rewrite\":\"Sales rose sharply.\",\"corrections\":[],\"summary\":\"Khá tốt.\"}";
    }

    private static String judgment(String code, String judgment, String excerpt) {
        String quote = "NOT_ASSESSED".equals(judgment) ? "" : excerpt;
        return "{\"code\":\"" + code + "\",\"judgment\":\"" + judgment + "\",\"excerpt\":\"" + quote
                + "\",\"reason\":\"Vì có dẫn chứng.\",\"fix\":\"Hãy sửa lại.\"}";
    }

    private static LearningContentClient.KnowledgePoint kp(UUID id, String code) {
        return new LearningContentClient.KnowledgePoint(id, code, "Knowledge point " + code, "PROCEDURE", "WRITING",
                null, false);
    }
}
