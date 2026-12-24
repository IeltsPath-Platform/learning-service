package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.GradingExpiryV1;
import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.curriculum.result.SubmissionResult;
import com.ieltspath.learning.application.curriculum.usecase.CompleteLessonUseCase;
import com.ieltspath.learning.application.curriculum.usecase.GetLessonUseCase;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.curriculum.usecase.SubmitLessonExerciseUseCase;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.exception.LlmUnavailableException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonSummary;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Question;
import com.ieltspath.learning.application.shared.port.LlmClient;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.usecase.GetWritingSubmissionUseCase;
import com.ieltspath.learning.application.writing.usecase.HumanReviewUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitLessonEssayToExaminerUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitLessonEssayUseCase;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.infrastructure.messaging.GradingExpiryListener;
import com.ieltspath.learning.infrastructure.scheduler.WritingGradingJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A lesson with a writing block completes when its exercise blocks passed and every writing block is done: graded (passed or
 * not), or sent to an examiner whose review request is stored. A cancelled or closed review takes the block back unless
 * another essay keeps it done. Real PostgreSQL; Content, Access, the LLM and Assessment are stubs, and the Content stubs
 * fail the test when they are called while a transaction is open.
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
class LessonWritingCompletionIntegrationTest {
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
    private static final UUID EXAMINER = UUID.randomUUID();
    private static final UUID TOPIC = UUID.randomUUID();
    private static final UUID LESSON_A = UUID.randomUUID();
    private static final UUID LESSON_B = UUID.randomUUID();
    private static final UUID LESSON_W = UUID.randomUUID();
    private static final UUID LESSON_R = UUID.randomUUID();
    private static final UUID LESSON_S = UUID.randomUUID();
    private static final UUID EXERCISE_BLOCK = UUID.randomUUID();
    private static final UUID EXERCISE_QUESTION = UUID.randomUUID();
    private static final UUID ESSAY_BLOCK = UUID.randomUUID();
    private static final UUID WRITING_ONLY_BLOCK = UUID.randomUUID();
    private static final UUID SHORT_BLOCK = UUID.randomUUID();
    private static final UUID READING_BLOCK = UUID.randomUUID();
    private static final UUID READING_QUESTION = UUID.randomUUID();
    private static final UUID KP = UUID.randomUUID();
    private static final UUID ESSAY_KP = UUID.randomUUID();
    private static final String SHORT_ANSWER = "The chart shows that tea sales rose sharply while coffee sales stayed flat "
            + "over the whole period, and tea was always the more popular drink in every single year.";
    private static final String ESSAY = ("Cities should plant more trees because trees cool streets, clean the air "
            + "and make people calmer. ").repeat(4);

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired GetLessonUseCase getLessonUseCase;
    @Autowired CompleteLessonUseCase completeLessonUseCase;
    @Autowired SubmitLessonExerciseUseCase submitLessonExerciseUseCase;
    @Autowired SubmitLessonEssayUseCase submitLessonEssayUseCase;
    @Autowired SubmitLessonEssayToExaminerUseCase submitToExaminer;
    @Autowired GetWritingSubmissionUseCase getWritingSubmissionUseCase;
    @Autowired HumanReviewUseCase humanReviews;
    @Autowired GradingExpiryListener expiryListener;
    @Autowired WritingGradingJob writingGradingJob;
    @Autowired RefreshLearningTopicsUseCase topics;
    @MockitoBean LearningContentClient content;
    @MockitoBean AccessClient access;
    @MockitoBean LlmClient llm;
    @MockitoBean HumanReviewClient client;

    private final UUID review = UUID.randomUUID();

    @BeforeEach
    void seed() {
        jdbc.execute("""
                TRUNCATE writing_counted_prompts, review_theory_checks, diagnostic_probes, diagnostic_sessions, review_sets,
                review_items, lesson_exercise_submissions, kp_evidence, lesson_progress, topic_progress,
                knowledge_point_catalog, topic_test_assignments, assessment_result_versions, human_review_outcomes,
                human_review_requests, writing_grading_requests, lesson_writing_submissions, llm_daily_usage, kp_mastery_profiles,
                question_attempt_events RESTART IDENTITY
                """);
        reset(content, access, llm, client);
        LearningContentClientTestSupport.stubLessonAccessSummaries(content);
        when(content.getActiveRubric(anyString())).thenAnswer(invocation -> rubric(invocation.getArgument(0)));
        when(content.activeErrorTypes("WRITING")).thenReturn(List.of(new LearningContentClient.ErrorType("GRAMMAR",
                "Grammar", "GRAMMAR", 1, "Fix grammar")));
        stubTopic(true);
        layout(lessonA(), lessonB());
        when(llm.configured()).thenReturn(true);
        when(access.balance()).thenReturn(60L);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenAnswer(invocation -> UUID.randomUUID());
        when(client.consumeCredit(any())).thenReturn(new HumanReviewClient.CreditCharge(4, true));
        when(client.createReview(any())).thenReturn(review);
        topics.execute(USER);
    }

    // ---- when a writing lesson is complete ----

    @Test
    void aWritingLessonIsNotCompleteUntilItsEssayIsGradedWhetherPassedOrNot() {
        SubmissionResult exercise = passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);

        assertTrue(exercise.blockPassed());
        assertFalse(exercise.lessonCompleted(), "the writing block is still to do");
        assertFalse(completed(LESSON_A));
        assertNextLessonLocked();

        llmReplies(grade("5.0"));
        WritingSubmissionResult essay = sendEssay(LESSON_A, ESSAY_BLOCK, UUID.randomUUID());

        assertEquals("GRADED", essay.status());
        assertFalse(essay.passed(), "5.0 is below the pass band, and the block is done all the same");
        assertTrue(completed(LESSON_A));
        assertTrue(blockPassed(LESSON_A, ESSAY_BLOCK));
        assertNextLessonOpens();
    }

    @Test
    void aFailedGradingAndAGradeStillToBePaidForDoNotFinishTheBlockUntilPaid() {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        when(llm.completeJson(any(), any())).thenThrow(new LlmUnavailableException(500));

        WritingSubmissionResult failed = sendEssay(LESSON_A, ESSAY_BLOCK, UUID.randomUUID());

        assertEquals("FAILED", failed.status());
        assertFalse(completed(LESSON_A));
        assertFalse(blockPassed(LESSON_A, ESSAY_BLOCK));
        assertNextLessonLocked();

        reset(llm);
        when(llm.configured()).thenReturn(true);
        llmReplies(grade("7"));
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenThrow(new InsufficientPointsException());
        UUID request = UUID.randomUUID();

        WritingSubmissionResult pending = sendEssay(LESSON_A, ESSAY_BLOCK, request);

        assertEquals("PAYMENT_PENDING", pending.status());
        assertFalse(completed(LESSON_A), "a grade the learner has not paid for is not shown, so the block is not done");
        assertNextLessonLocked();

        reset(access);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenReturn(UUID.randomUUID());
        WritingSubmissionResult paid = sendEssay(LESSON_A, ESSAY_BLOCK, request);

        assertEquals("GRADED", paid.status());
        assertTrue(completed(LESSON_A));
        assertNextLessonOpens();
    }

    @Test
    void theLastMissingPieceCanBeTheExerciseOrTheEssay() {
        llmReplies(grade("6.5"));
        sendEssay(LESSON_A, ESSAY_BLOCK, UUID.randomUUID());
        assertTrue(blockPassed(LESSON_A, ESSAY_BLOCK));
        assertFalse(completed(LESSON_A), "the exercise is still to pass");

        SubmissionResult exercise = passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);

        assertTrue(exercise.lessonCompleted());
        assertTrue(completed(LESSON_A));
        assertNextLessonOpens();
    }

    @Test
    void aPremiumEssaySettledByTheGradingJobCompletesTheLessonWithoutTheLearnerReadingIt() {
        when(access.premium()).thenReturn(true);
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        llmReplies(grade("6.5"));

        WritingSubmissionResult sent = submitLessonEssayUseCase.execute(USER, LESSON_A, ESSAY_BLOCK, UUID.randomUUID(),
                ESSAY);
        assertEquals("GRADING", sent.status());
        assertEquals(1, writingGradingJob.gradeDue());

        assertEquals("GRADED", status(sent.submissionId()));
        assertTrue(completed(LESSON_A));
        assertTrue(blockPassed(LESSON_A, ESSAY_BLOCK));
    }

    @Test
    void aLessonOfOnlyWritingCompletesWhenItsWritingIsDoneAndCompleteIsRefusedUntilThen() {
        layout(lessonOnlyWriting());

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> completeLessonUseCase.execute(USER, LESSON_W));
        assertEquals(409, refused.getStatus());
        assertEquals("LESSON_HAS_WRITING", refused.getCode());
        assertFalse(completed(LESSON_W));

        llmReplies(grade("5.0"));
        sendEssay(LESSON_W, WRITING_ONLY_BLOCK, UUID.randomUUID());

        assertTrue(completed(LESSON_W), "no call to complete is needed");
        assertEquals(LESSON_W, completeLessonUseCase.execute(USER, LESSON_W), "and one changes nothing");
    }

    @Test
    void aReadingLessonStillCompletesWhenItsExercisePassesAndTouchesNoWritingData() {
        layout(lessonOnlyReading());

        SubmissionResult exercise = passExercise(LESSON_R, READING_BLOCK, READING_QUESTION);

        assertTrue(exercise.lessonCompleted());
        assertTrue(completed(LESSON_R));
        assertEquals(0, count("lesson_writing_submissions"));
        assertEquals(0, count("human_review_requests"));
    }

    // ---- sent straight to an examiner ----

    @Test
    void theBlockIsDoneOnlyOnceTheExaminerRequestIsStored() {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        UUID request = UUID.randomUUID();

        when(client.consumeCredit(any())).thenThrow(new LearningRequestException(402, "HUMAN_GRADING_CREDIT_REQUIRED",
                "Bạn chưa có lượt chấm bởi giám khảo."));
        LearningRequestException noCredit = assertThrows(LearningRequestException.class, () -> toExaminer(request));
        assertEquals("HUMAN_GRADING_CREDIT_REQUIRED", noCredit.getCode());
        assertEquals(1, count("lesson_writing_submissions WHERE status = 'AWAITING_EXAMINER'"));
        assertEquals(0, count("human_review_requests"));
        assertFalse(completed(LESSON_A));
        assertNextLessonLocked();

        reset(client);
        when(client.consumeCredit(any())).thenReturn(new HumanReviewClient.CreditCharge(3, true));
        when(client.createReview(any())).thenThrow(new LearningRequestException(409, "EXAMINER_UNAVAILABLE",
                "Giám khảo này đã kín lịch."));
        LearningRequestException refusedByAssessment = assertThrows(LearningRequestException.class,
                () -> toExaminer(request));
        assertEquals("EXAMINER_UNAVAILABLE", refusedByAssessment.getCode());
        verify(client).refundCredit(any());
        assertEquals(1, count("lesson_writing_submissions"), "the resend continued the stored essay");
        assertEquals(0, count("human_review_requests"));
        assertFalse(completed(LESSON_A));
        assertFalse(blockPassed(LESSON_A, ESSAY_BLOCK));

        reset(client);
        when(client.consumeCredit(any())).thenReturn(new HumanReviewClient.CreditCharge(3, true));
        when(client.createReview(any())).thenReturn(review);
        WritingSubmissionResult sent = toExaminer(request);

        assertEquals("AWAITING_EXAMINER", sent.status());
        assertEquals(1, count("human_review_requests"));
        assertTrue(completed(LESSON_A));
        assertTrue(blockPassed(LESSON_A, ESSAY_BLOCK));
        assertNextLessonOpens();
    }

    @Test
    void aResendOfTheSameRequestChangesNothingAndAnotherLearnersRequestIdIsAConflict() {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        UUID request = UUID.randomUUID();
        WritingSubmissionResult sent = toExaminer(request);

        WritingSubmissionResult again = toExaminer(request);

        assertEquals(sent.submissionId(), again.submissionId());
        assertEquals(1, count("lesson_writing_submissions"));
        assertEquals(1, count("human_review_requests"));
        verify(client, times(1)).createReview(any());
        assertTrue(completed(LESSON_A));

        LearningRequestException conflict = assertThrows(LearningRequestException.class,
                () -> submitToExaminer.execute(OTHER_USER, LESSON_A, ESSAY_BLOCK, request, ESSAY, EXAMINER));
        assertEquals(409, conflict.getStatus());
        assertEquals("REQUEST_CONFLICT", conflict.getCode());
    }

    @Test
    void aShortWritingAnswerGoesToTheExaminerWithItsChecklistAndNeverAsksContentForARubric() {
        layout(lessonWithShortWriting());

        WritingSubmissionResult sent = submitToExaminer.execute(USER, LESSON_S, SHORT_BLOCK, UUID.randomUUID(),
                SHORT_ANSWER, EXAMINER);

        assertEquals("AWAITING_EXAMINER", sent.status());
        assertEquals("SHORT", sent.task());
        assertEquals(1, count("lesson_writing_submissions"));
        assertEquals(1, count("human_review_requests"));
        ArgumentCaptor<HumanReviewClient.CreateReview> created = ArgumentCaptor.forClass(HumanReviewClient.CreateReview.class);
        verify(client).createReview(created.capture());
        assertEquals("SHORT", created.getValue().task());
        assertNull(created.getValue().rubricCode());
        assertEquals(List.of(new HumanReviewClient.ChecklistItem("OV_TREND", "States the main trend")),
                created.getValue().checklist());
        verify(content, never()).getActiveRubric(any());
    }

    @Test
    void aShortWritingAnswerOutsideItsWordRangeIsRefusedBeforeAnythingIsStoredOrSpent() {
        layout(lessonWithShortWriting());

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> submitToExaminer.execute(USER, LESSON_S, SHORT_BLOCK, UUID.randomUUID(),
                        "word ".repeat(100).trim(), EXAMINER));

        assertEquals("ESSAY_TOO_LONG", refused.getCode());
        assertEquals(0, count("lesson_writing_submissions"));
        verifyNoInteractions(client);
    }

    // ---- an examiner review that no longer stands ----

    @Test
    void cancellingTheReviewTakesTheBlockAndTheCompletionBackAndWritingAgainRestoresThem() {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        WritingSubmissionResult sent = toExaminer(UUID.randomUUID());
        assertTrue(completed(LESSON_A));

        humanReviews.cancel(USER, review);

        assertFalse(completed(LESSON_A));
        assertFalse(blockPassed(LESSON_A, ESSAY_BLOCK));
        assertTrue(blockPassed(LESSON_A, EXERCISE_BLOCK), "the exercise stays passed");
        assertEquals(1, count("human_review_requests WHERE closed_at IS NOT NULL"));
        verify(client).refundCredit(sent.submissionId());
        assertNextLessonLocked();

        llmReplies(grade("5.5"));
        sendEssay(LESSON_A, ESSAY_BLOCK, UUID.randomUUID());

        assertTrue(completed(LESSON_A));
        assertNextLessonOpens();
    }

    @Test
    void cancellingTheReviewKeepsTheBlockWhenAnotherEssayOfItIsGraded() {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        toExaminer(UUID.randomUUID());
        llmReplies(grade("5.0"));
        sendEssay(LESSON_A, ESSAY_BLOCK, UUID.randomUUID());

        humanReviews.cancel(USER, review);

        assertTrue(completed(LESSON_A));
        assertTrue(blockPassed(LESSON_A, ESSAY_BLOCK));
        assertNextLessonOpens();
    }

    @Test
    void aReviewAssessmentClosedForWantOfAGraderIsTakenBackLikeACancelledOne() throws Exception {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        WritingSubmissionResult sent = toExaminer(UUID.randomUUID());
        assertTrue(completed(LESSON_A));

        expiryListener.onGradingExpiry(expiry("WRITING", USER, sent.submissionId()));

        assertFalse(completed(LESSON_A));
        assertFalse(blockPassed(LESSON_A, ESSAY_BLOCK));
        assertNextLessonLocked();

        // The same notice again, and a notice of a Speaking review, change nothing more.
        expiryListener.onGradingExpiry(expiry("WRITING", USER, sent.submissionId()));
        expiryListener.onGradingExpiry(expiry("SPEAKING", USER, UUID.randomUUID()));
        assertFalse(completed(LESSON_A));
    }

    @Test
    void aClosedReviewKeepsTheBlockWhenAnotherEssayIsGradedAndIgnoresSomeoneElsesEssay() throws Exception {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        WritingSubmissionResult sent = toExaminer(UUID.randomUUID());
        llmReplies(grade("6.5"));
        sendEssay(LESSON_A, ESSAY_BLOCK, UUID.randomUUID());

        expiryListener.onGradingExpiry(expiry("WRITING", OTHER_USER, sent.submissionId()));
        assertEquals(0, count("human_review_requests WHERE closed_at IS NOT NULL"), "not the learner's essay");
        expiryListener.onGradingExpiry(expiry("WRITING", USER, sent.submissionId()));

        assertEquals(1, count("human_review_requests WHERE closed_at IS NOT NULL"));
        assertTrue(completed(LESSON_A));
        assertTrue(blockPassed(LESSON_A, ESSAY_BLOCK));
    }

    @Test
    void aTopicPassedOnlyThroughItsLessonsIsNoLongerPassedWhenItsLastLessonIsTakenBack() {
        stubTopic(false);
        layout(lessonA());
        topics.execute(USER);
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        toExaminer(UUID.randomUUID());
        assertTrue(topicPassed(), "the only lesson is complete, so the topic is passed");

        humanReviews.cancel(USER, review);

        assertFalse(completed(LESSON_A));
        assertFalse(topicPassed());
    }

    // ---- opening a lesson heals what a missed completion left ----

    @Test
    void openingALessonRecordsAWritingBlockThatIsDoneAndCompletesTheLesson() {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        insertExaminerEssay(true);
        assertFalse(completed(LESSON_A));

        var opened = getLessonUseCase.execute(USER, LESSON_A);

        assertEquals("COMPLETED", opened.status());
        assertTrue(completed(LESSON_A));
        assertTrue(blockPassed(LESSON_A, ESSAY_BLOCK));
        assertNextLessonOpens();
    }

    @Test
    void openingALessonDoesNotCountAnEssayWaitingForAnExaminerWithoutARequest() {
        passExercise(LESSON_A, EXERCISE_BLOCK, EXERCISE_QUESTION);
        insertExaminerEssay(false);

        var opened = getLessonUseCase.execute(USER, LESSON_A);

        assertEquals("AVAILABLE", opened.status());
        assertFalse(completed(LESSON_A));
        assertFalse(blockPassed(LESSON_A, ESSAY_BLOCK));
    }

    // ---- lessons completed before writing blocks counted ----

    @Test
    void aLessonCompletedBeforeStaysCompletedWhateverHappensToItsWritingBlock() {
        jdbc.update("INSERT INTO lesson_progress (user_id, lesson_id, topic_id, lesson_sort_order, knowledge_point_ids, "
                        + "passed_block_ids, completed_at, grandfathered) VALUES (?, ?, ?, 1, ARRAY[]::uuid[], "
                        + "ARRAY[?]::text[], now(), false)",
                USER, LESSON_A, TOPIC, EXERCISE_BLOCK.toString());

        llmReplies(grade("5.0"));
        sendEssay(LESSON_A, ESSAY_BLOCK, UUID.randomUUID());
        assertTrue(completed(LESSON_A));
        assertFalse(blockPassed(LESSON_A, ESSAY_BLOCK), "a completed lesson is not touched by a writing block");

        toExaminer(UUID.randomUUID());
        humanReviews.cancel(USER, review);

        assertTrue(completed(LESSON_A));
        assertNextLessonOpens();
    }

    // ---- fixtures ----

    private void stubTopic(boolean withTest) {
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "WRITING", "Writing",
                900, null, List.of(kp(KP), kp(ESSAY_KP)), LearningSkill.WRITING, withTest)));
    }

    /**
     * What Content answers for the topic: these lessons in this order. Each Content read the completion needs fails the
     * test when it is made while a transaction is open.
     */
    private void layout(Lesson... lessons) {
        for (Lesson lesson : lessons) {
            when(content.getLesson(lesson.lessonId())).thenAnswer(invocation -> outsideTransaction("getLesson", lesson));
        }
        List<LessonSummary> summaries = Arrays.stream(lessons).map(lesson -> new LessonSummary(lesson.lessonId(), TOPIC,
                lesson.code(), lesson.title(), null, lesson.sortOrder(), lesson.knowledgePointIds(), List.of())).toList();
        when(content.getTopicLessons(TOPIC)).thenAnswer(invocation -> outsideTransaction("getTopicLessons", summaries));
        when(content.lessonPracticeSets(any(UUID.class))).thenAnswer(invocation ->
                outsideTransaction("lessonPracticeSets", List.<LessonPracticeSet>of()));
    }

    private static <T> T outsideTransaction(String call, T answer) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new AssertionError("Content was asked inside a transaction: " + call);
        }
        return answer;
    }

    private static Lesson lesson(UUID id, int sortOrder, Block... blocks) {
        return new Lesson(id, TOPIC, "L" + sortOrder, "Lesson " + sortOrder, null, sortOrder, List.of(KP, ESSAY_KP),
                List.of(blocks));
    }

    private static Block exerciseBlock(UUID blockId, UUID questionVersion, int sortOrder) {
        return new Block(blockId, "EXERCISE", sortOrder, null, null, null,
                List.of(new Question(questionVersion, 1, "Pick A",
                        List.of(new LearningContentClient.Option("A", "a", 1), new LearningContentClient.Option("B", "b", 2)),
                        Map.of("type", "CHOICE", "correct", "A"), null, List.of(KP))), "EXERCISE");
    }

    private static Block essayBlock(UUID blockId, int sortOrder) {
        return new Block(blockId, "EXERCISE", sortOrder, null, null, null,
                List.of(new Question(UUID.randomUUID(), 1, "Should cities plant more trees?", null,
                        Map.of("type", "ESSAY", "task", "TASK_2", "minWords", 250, "passBand", 6.0), "Model essay",
                        List.of(ESSAY_KP), null, null, UUID.randomUUID())), "ESSAY");
    }

    private static Block shortBlock(UUID blockId, int sortOrder) {
        return new Block(blockId, "EXERCISE", sortOrder, null, null, null,
                List.of(new Question(UUID.randomUUID(), 1, "Describe the chart in one paragraph.", null,
                        Map.of("type", "ESSAY", "task", "SHORT", "format", "PARAGRAPH", "minWords", 20, "maxWords", 80,
                                "checklist", List.of(Map.of("code", "OV_TREND", "knowledgePointId", ESSAY_KP.toString(),
                                        "criterion", "States the main trend"))),
                        "Model", List.of(ESSAY_KP), null, null, UUID.randomUUID())), "ESSAY");
    }

    private static Lesson lessonA() {
        return lesson(LESSON_A, 1, exerciseBlock(EXERCISE_BLOCK, EXERCISE_QUESTION, 1), essayBlock(ESSAY_BLOCK, 2));
    }

    private static Lesson lessonB() {
        return lesson(LESSON_B, 2);
    }

    private static Lesson lessonOnlyWriting() {
        return lesson(LESSON_W, 1, essayBlock(WRITING_ONLY_BLOCK, 1));
    }

    private static Lesson lessonOnlyReading() {
        return lesson(LESSON_R, 1, exerciseBlock(READING_BLOCK, READING_QUESTION, 1));
    }

    private static Lesson lessonWithShortWriting() {
        return lesson(LESSON_S, 1, shortBlock(SHORT_BLOCK, 1));
    }

    private SubmissionResult passExercise(UUID lesson, UUID block, UUID question) {
        return submitLessonExerciseUseCase.execute(USER, lesson, block, new SubmitExerciseCommand(UUID.randomUUID(),
                List.of(new SubmitExerciseCommand.Answer(question, "A"))));
    }

    /** What the web does: send the essay, let the grading job run, then read the submission, which also settles a grade owed. */
    private WritingSubmissionResult sendEssay(UUID lesson, UUID block, UUID request) {
        WritingSubmissionResult sent = submitLessonEssayUseCase.execute(USER, lesson, block, request, ESSAY);
        if (!"GRADING".equals(sent.status())) return sent;
        writingGradingJob.gradeDue();
        return getWritingSubmissionUseCase.execute(USER, sent.submissionId());
    }

    private WritingSubmissionResult toExaminer(UUID request) {
        return submitToExaminer.execute(USER, LESSON_A, ESSAY_BLOCK, request, ESSAY, EXAMINER);
    }

    private void insertExaminerEssay(boolean withRequest) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO lesson_writing_submissions (id, user_id, lesson_id, block_id, source, question_version_id,
                    knowledge_point_ids, request_id, essay_text, word_count, prompt_snapshot, status, point_cost,
                    grading_started_at, submitted_at)
                VALUES (?, ?, ?, ?, 'LESSON_BLOCK', ?, ARRAY[]::uuid[], ?, 'An essay', 2,
                    CAST('{"task":"TASK_2"}' AS jsonb), 'AWAITING_EXAMINER', 0, now(), now())
                """, id, USER, LESSON_A, ESSAY_BLOCK, UUID.randomUUID(), UUID.randomUUID());
        if (withRequest) {
            jdbc.update("INSERT INTO human_review_requests (submission_id, user_id, review_submission_id) VALUES (?, ?, ?)",
                    id, USER, UUID.randomUUID());
        }
    }

    private Message expiry(String skill, UUID learner, UUID submission) throws Exception {
        GradingExpiryV1 event = new GradingExpiryV1(UUID.randomUUID(), GradingExpiryV1.EVENT_TYPE,
                Instant.parse("2026-12-07T09:10:00Z"), learner, EXAMINER, UUID.randomUUID(), submission, skill);
        MessageProperties properties = new MessageProperties();
        properties.setReceivedRoutingKey(AssessmentMessaging.GRADING_EXPIRY_ROUTING_KEY);
        return MessageBuilder.withBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8))
                .andProperties(properties).build();
    }

    private void assertNextLessonLocked() {
        LearningGateException locked = assertThrows(LearningGateException.class,
                () -> getLessonUseCase.execute(USER, LESSON_B));
        assertEquals("LESSON_LOCKED", locked.getCode());
    }

    private void assertNextLessonOpens() {
        assertEquals(LESSON_B, getLessonUseCase.execute(USER, LESSON_B).lessonId());
    }

    private boolean completed(UUID lesson) {
        return jdbc.queryForList("SELECT 1 FROM lesson_progress WHERE user_id = ? AND lesson_id = ? "
                + "AND completed_at IS NOT NULL", Integer.class, USER, lesson).size() == 1;
    }

    private boolean blockPassed(UUID lesson, UUID block) {
        return jdbc.queryForObject("SELECT count(*) FROM lesson_progress WHERE user_id = ? AND lesson_id = ? "
                + "AND CAST(? AS text) = ANY (passed_block_ids)", Integer.class, USER, lesson, block.toString()) == 1;
    }

    private boolean topicPassed() {
        return jdbc.queryForList("SELECT 1 FROM topic_progress WHERE user_id = ? AND topic_id = ? "
                + "AND passed_at IS NOT NULL", Integer.class, USER, TOPIC).size() == 1;
    }

    private String status(UUID submission) {
        return jdbc.queryForObject("SELECT status FROM lesson_writing_submissions WHERE id = ?", String.class, submission);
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
