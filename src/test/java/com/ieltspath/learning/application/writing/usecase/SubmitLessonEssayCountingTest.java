package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.exception.LlmUnavailableException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LlmClient;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.infrastructure.persistence.LearningContentClientTestSupport;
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
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Only the first successfully graded essay of a learner on a prompt is mastery evidence; everything after it is graded
 * and commented but writes none. Real PostgreSQL; Content, Access and the LLM are stubs.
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
class SubmitLessonEssayCountingTest {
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
    private static final UUID ESSAY_BLOCK = UUID.randomUUID();
    private static final UUID KP = UUID.randomUUID();
    private static final UUID ESSAY_KP = UUID.randomUUID();
    private static final UUID QUESTION = UUID.randomUUID();
    private static final UUID FIRST_VERSION = UUID.randomUUID();
    private static final String ESSAY = ("Cities should plant more trees because trees cool streets, clean the air "
            + "and make people calmer. ").repeat(4);

    @Autowired JdbcTemplate jdbc;
    @Autowired SubmitLessonEssayUseCase submitLessonEssayUseCase;
    @Autowired SubmitEssayRevisionUseCase submitEssayRevisionUseCase;
    @Autowired GetWritingSubmissionUseCase getWritingSubmissionUseCase;
    @Autowired RefreshLearningTopicsUseCase topics;
    @Autowired WritingMasteryCounting counting;
    @Autowired com.ieltspath.learning.infrastructure.scheduler.WritingGradingJob writingGradingJob;
    @MockitoBean LearningContentClient content;
    @MockitoBean AccessClient access;
    @MockitoBean LlmClient llm;

    @BeforeEach
    void seed() {
        jdbc.execute("""
                TRUNCATE writing_counted_prompts, review_theory_checks, diagnostic_probes, diagnostic_sessions, review_sets,
                review_items, lesson_exercise_submissions, kp_evidence, lesson_progress, topic_progress,
                knowledge_point_catalog, topic_test_assignments, assessment_result_versions, human_review_outcomes,
                human_review_requests, writing_grading_requests, lesson_writing_submissions, llm_daily_usage, kp_mastery_profiles,
                question_attempt_events RESTART IDENTITY
                """);
        reset(content, access, llm);
        LearningContentClientTestSupport.stubLessonAccessSummaries(content);
        when(content.getActiveRubric(anyString())).thenAnswer(invocation -> rubric(invocation.getArgument(0)));
        when(content.activeErrorTypes("WRITING")).thenReturn(List.of(new LearningContentClient.ErrorType("GRAMMAR",
                "Grammar", "GRAMMAR", 1, "Fix grammar")));
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING",
                "Writing", 900, null, List.of(kp(KP), kp(ESSAY_KP)), LearningSkill.WRITING, true)));
        when(content.getTopicLessons(TOPIC)).thenReturn(List.of(new LearningContentClient.LessonSummary(LESSON, TOPIC,
                "L4", "Essay lesson", null, 1, List.of(KP, ESSAY_KP), List.of(EXERCISE_BLOCK))));
        stubLesson(FIRST_VERSION, QUESTION);
        when(llm.configured()).thenReturn(true);
        when(access.balance()).thenReturn(60L);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenAnswer(invocation -> UUID.randomUUID());
        topics.execute(USER);
    }

    @Test
    void theFirstGradedEssayIsEvidenceEvenWhenItFailsAndHoldsThePrompt() {
        llmReplies(grade("5.0"));

        WritingSubmissionResult first = sendEssay(UUID.randomUUID());

        assertEquals(List.of(false), evidenceCorrectness());
        Map<String, Object> held = jdbc.queryForMap("SELECT source, submission_ref FROM writing_counted_prompts "
                + "WHERE user_id = ? AND question_id = ?", USER, QUESTION);
        assertEquals("LESSON", held.get("source"));
        assertEquals(first.submissionId(), held.get("submission_ref"));
        assertTrue(firstSubmissionFlag(first.submissionId()));
    }

    @Test
    void aSecondEssayOnTheSameBlockThatPassesWritesNoEvidenceAndIsLoggedAsARepeat() {
        llmReplies(grade("5.0"), grade("7.0"));
        sendEssay(UUID.randomUUID());

        WritingSubmissionResult second = sendEssay(UUID.randomUUID());

        assertEquals("GRADED", second.status());
        assertTrue(second.passed(), "it is graded and commented as usual");
        assertEquals(List.of(false), evidenceCorrectness(), "the first essay stays the only evidence");
        assertEquals(false, firstSubmissionFlag(second.submissionId()));
        assertEquals(1, count("writing_counted_prompts"));
    }

    @Test
    void aRevisionOfTheCountedEssayWritesNoEvidence() {
        llmReplies(grade("5.0"), grade("7.0"));
        WritingSubmissionResult first = sendEssay(UUID.randomUUID());

        WritingSubmissionResult revised = graded(submitEssayRevisionUseCase.execute(USER, first.submissionId(),
                UUID.randomUUID(), ESSAY + "Trees also lower noise. "));

        assertEquals("GRADED", revised.status());
        assertEquals(List.of(false), evidenceCorrectness());
        assertEquals(false, firstSubmissionFlag(revised.submissionId()));
    }

    @Test
    void aFailedGradingNeverCountsSoTheNextSuccessfulEssayDoes() {
        when(llm.completeJson(any(), any())).thenThrow(new LlmUnavailableException(500));
        WritingSubmissionResult failed = sendEssay(UUID.randomUUID());
        assertEquals("FAILED", failed.status());
        assertEquals(0, count("writing_counted_prompts"));
        assertEquals(0, count("kp_evidence"));

        reset(llm);
        when(llm.configured()).thenReturn(true);
        llmReplies(grade("6.5"));
        WritingSubmissionResult next = sendEssay(UUID.randomUUID());

        assertEquals("GRADED", next.status());
        assertEquals(List.of(true), evidenceCorrectness());
        assertEquals(next.submissionId(), jdbc.queryForObject("SELECT submission_ref FROM writing_counted_prompts "
                + "WHERE user_id = ?", UUID.class, USER));
    }

    @Test
    void anEssayOnANewVersionOfTheSameQuestionDoesNotCountAgain() {
        llmReplies(grade("5.0"), grade("7.0"));
        sendEssay(UUID.randomUUID());
        stubLesson(UUID.randomUUID(), QUESTION);

        WritingSubmissionResult onNewVersion = sendEssay(UUID.randomUUID());

        assertEquals("GRADED", onNewVersion.status());
        assertEquals(List.of(false), evidenceCorrectness());
        assertEquals(false, firstSubmissionFlag(onNewVersion.submissionId()));
    }

    @Test
    void theEvidenceNamesTheQuestionVersionOfTheEssay() {
        llmReplies(grade("6.5"));

        sendEssay(UUID.randomUUID());

        assertEquals(FIRST_VERSION, jdbc.queryForObject("SELECT question_version_id FROM kp_evidence "
                + "WHERE source = 'lesson_writing'", UUID.class));
        assertEquals(QUESTION, jdbc.queryForObject("SELECT question_id FROM lesson_writing_submissions", UUID.class));
    }

    @Test
    void aPromptWithoutAQuestionIdRefusesTheEssayBeforeAnythingIsStored() {
        stubLesson(FIRST_VERSION, null);

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> submitLessonEssayUseCase.execute(USER, LESSON, ESSAY_BLOCK, UUID.randomUUID(), ESSAY));

        assertEquals(503, refused.getStatus());
        assertEquals("ESSAY_PROMPT_UNIDENTIFIED", refused.getCode());
        assertEquals(0, count("lesson_writing_submissions"));
        verify(llm, never()).completeJson(any(), any());
    }

    @Test
    void aPromptGivenBackByAnAcceptedReportIsCountedByTheNextEssay() {
        llmReplies(grade("5.0"), grade("7.0"));
        WritingSubmissionResult first = sendEssay(UUID.randomUUID());
        jdbc.update("DELETE FROM kp_evidence WHERE source = 'lesson_writing'");
        assertTrue(counting.release(USER, first.submissionId()));

        WritingSubmissionResult second = sendEssay(UUID.randomUUID());

        assertEquals(List.of(true), evidenceCorrectness());
        assertTrue(firstSubmissionFlag(second.submissionId()));
        assertEquals(second.submissionId(), jdbc.queryForObject("SELECT submission_ref FROM writing_counted_prompts "
                + "WHERE user_id = ?", UUID.class, USER));
    }

    @Test
    void anEssayWhosePromptHasNoKnownKnowledgePointDoesNotKeepThePrompt() {
        llmReplies(grade("5.0"), grade("6.5"));
        stubLesson(FIRST_VERSION, QUESTION, UUID.randomUUID());

        WritingSubmissionResult first = sendEssay(UUID.randomUUID());

        assertEquals("GRADED", first.status());
        assertEquals(0, count("kp_evidence WHERE source = 'lesson_writing'"));
        assertEquals(0, count("writing_counted_prompts"), "an essay that wrote no evidence holds nothing");

        stubLesson(FIRST_VERSION, QUESTION, ESSAY_KP);
        WritingSubmissionResult second = sendEssay(UUID.randomUUID());

        assertEquals("GRADED", second.status());
        assertEquals(List.of(true), evidenceCorrectness());
        assertTrue(firstSubmissionFlag(second.submissionId()));
        assertEquals(second.submissionId(), jdbc.queryForObject("SELECT submission_ref FROM writing_counted_prompts "
                + "WHERE user_id = ? AND question_id = ?", UUID.class, USER, QUESTION));
    }

    private void stubLesson(UUID essayVersion, UUID questionId) {
        stubLesson(essayVersion, questionId, ESSAY_KP);
    }

    private void stubLesson(UUID essayVersion, UUID questionId, UUID essayKp) {
        var exercise = new LearningContentClient.Block(EXERCISE_BLOCK, "EXERCISE", 1, null, null, null,
                List.of(new LearningContentClient.Question(UUID.randomUUID(), 1, "Pick A",
                        List.of(new LearningContentClient.Option("A", "a", 1), new LearningContentClient.Option("B", "b", 2)),
                        Map.of("type", "CHOICE", "correct", "A"), null, List.of(KP))), "EXERCISE");
        var essay = new LearningContentClient.Block(ESSAY_BLOCK, "EXERCISE", 2, null, null, null,
                List.of(new LearningContentClient.Question(essayVersion, 1, "Should cities plant more trees?", null,
                        Map.of("type", "ESSAY", "task", "TASK_2", "minWords", 250, "passBand", 6.0), "Model essay",
                        List.of(essayKp), null, null, questionId)), "ESSAY");
        when(content.getLesson(LESSON)).thenReturn(new LearningContentClient.Lesson(LESSON, TOPIC, "L4",
                "Essay lesson", null, 1, List.of(KP, ESSAY_KP), List.of(exercise, essay)));
    }

    /** What the web does: send the essay, let the grading job run, then read the submission to settle it. */
    private WritingSubmissionResult sendEssay(UUID request) {
        return graded(submitLessonEssayUseCase.execute(USER, LESSON, ESSAY_BLOCK, request, ESSAY));
    }

    private WritingSubmissionResult graded(WritingSubmissionResult sent) {
        if (!"GRADING".equals(sent.status())) return sent;
        writingGradingJob.gradeDue();
        return getWritingSubmissionUseCase.execute(USER, sent.submissionId());
    }

    private List<Boolean> evidenceCorrectness() {
        return jdbc.queryForList("SELECT correct FROM kp_evidence WHERE source = 'lesson_writing' ORDER BY ordinal",
                Boolean.class);
    }

    private boolean firstSubmissionFlag(UUID submission) {
        return jdbc.queryForObject("SELECT first_submission FROM question_attempt_events WHERE source_reference_id = ?",
                Boolean.class, submission);
    }

    private int count(String tableAndFilter) {
        return jdbc.queryForObject("SELECT count(*) FROM " + tableAndFilter, Integer.class);
    }

    private void llmReplies(String first, String... rest) {
        when(llm.completeJson(any(), any())).thenReturn(first, rest);
    }

    private static String grade(String band) {
        String criteria = String.join(",", List.of("TR", "CC", "LR", "GRA").stream()
                .map(code -> "{\"code\":\"%s\",\"band\":%s,\"comment\":\"i\"}".formatted(code, band)).toList());
        return "{\"criteria\":[" + criteria + "],\"corrections\":[],\"summary\":\"ok\",\"focus\":[]}";
    }

    private static LearningContentClient.Rubric rubric(String task) {
        var descriptor = new LearningContentClient.RubricBandDescriptor(new BigDecimal("6.0"), "Band six.");
        var criteria = (task.equals("TASK_1") ? List.of("TA", "CC", "LR", "GRA") : List.of("TR", "CC", "LR", "GRA"))
                .stream().map(code -> new LearningContentClient.RubricCriterion(code, code, "Description", 1,
                        List.of(descriptor))).toList();
        return new LearningContentClient.Rubric("IELTS_WRITING", task, 1, "source", criteria, List.of());
    }

    private static LearningContentClient.KnowledgePoint kp(UUID id) {
        return new LearningContentClient.KnowledgePoint(id, "KP", "Knowledge point", "PROCEDURE", "WRITING", null, false);
    }
}
