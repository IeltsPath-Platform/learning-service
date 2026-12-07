package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.curriculum.usecase.SubmitLessonExerciseUseCase;
import com.ieltspath.learning.application.practice.usecase.GetLessonPracticeSetsUseCase;
import com.ieltspath.learning.application.practice.usecase.GetPracticeAttemptUseCase;
import com.ieltspath.learning.application.practice.usecase.StartPracticeAttemptUseCase;
import com.ieltspath.learning.application.practice.usecase.SubmitPracticeAttemptUseCase;
import com.ieltspath.learning.application.review.command.SubmitReviewCommand;
import com.ieltspath.learning.application.review.usecase.GetReviewBasketUseCase;
import com.ieltspath.learning.application.review.usecase.GetReviewUseCase;
import com.ieltspath.learning.application.review.usecase.StartBasketReviewUseCase;
import com.ieltspath.learning.application.review.usecase.SubmitReviewUseCase;
import com.ieltspath.learning.application.shared.exception.InsufficientPointsException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.*;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LlmClient;
import com.ieltspath.learning.application.writing.usecase.SubmitPracticeEssayUseCase;
import com.ieltspath.learning.domain.practice.vo.PracticeStatus;
import com.ieltspath.learning.domain.practice.vo.PracticeSubmission;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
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
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Essays inside practice sets: graded and charged one by one, then counted when the set is submitted. */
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
class PracticeEssayIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db").withPassword(UUID.randomUUID().toString());

    private static final byte[] INTERNAL_KEY = new byte[32];
    static { new SecureRandom().nextBytes(INTERNAL_KEY); }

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
    private static final UUID BLOCK = UUID.randomUUID();
    private static final UUID BLOCK_QUESTION = UUID.randomUUID();
    private static final UUID KP_READING = UUID.randomUUID();
    private static final UUID KP_WRITING = UUID.randomUUID();
    private static final UUID TR_KP = UUID.randomUUID();
    private static final UUID CC_KP = UUID.randomUUID();
    private static final UUID LR_KP = UUID.randomUUID();
    private static final UUID GRA_KP = UUID.randomUUID();
    private static final UUID READING_SET = UUID.randomUUID();
    private static final UUID READING_VERSION = UUID.randomUUID();
    private static final UUID WRITING_SET = UUID.randomUUID();
    private static final UUID WRITING_VERSION = UUID.randomUUID();
    private static final UUID ESSAY = UUID.randomUUID();
    private static final UUID ESSAY_QUESTION = UUID.randomUUID();
    private static final List<UUID> READING_ITEMS = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    private static final String TEXT = ("Children learn better outdoors because real examples make lessons memorable "
            + "and fresh air helps them focus. ").repeat(4);

    @Autowired JdbcTemplate jdbc;
    @Autowired com.ieltspath.learning.application.writing.service.WritingSettings writingSettings;
    @Autowired RefreshLearningTopicsUseCase topics;
    @Autowired SubmitLessonExerciseUseCase submitExercise;
    @Autowired GetLessonPracticeSetsUseCase practiceSets;
    @Autowired StartPracticeAttemptUseCase startPractice;
    @Autowired GetPracticeAttemptUseCase getPractice;
    @Autowired SubmitPracticeEssayUseCase submitEssay;
    @Autowired com.ieltspath.learning.application.writing.usecase.GetWritingSubmissionUseCase getWritingSubmission;
    @Autowired com.ieltspath.learning.infrastructure.scheduler.WritingGradingJob writingGradingJob;
    @Autowired SubmitPracticeAttemptUseCase submitPractice;
    @Autowired GetReviewBasketUseCase basket;
    @Autowired GetReviewUseCase getReview;
    @Autowired StartBasketReviewUseCase startBasketReview;
    @Autowired SubmitReviewUseCase submitReview;
    @Autowired ReviewItemRepository reviewRepository;
    @MockitoBean LearningContentClient content;
    @MockitoBean AccessClient access;
    @MockitoBean LlmClient llm;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE writing_counted_prompts, human_review_requests, lesson_writing_submissions, llm_daily_usage, review_theory_checks, diagnostic_probes, diagnostic_sessions,review_sets, "
                + "review_items, practice_attempts, lesson_practice_passes, lesson_exercise_submissions, kp_evidence, "
                + "lesson_progress, topic_progress, knowledge_point_catalog, topic_test_assignments, "
                + "assessment_result_versions CASCADE");
        reset(content, access, llm);
        when(content.getActiveRubric(anyString())).thenAnswer(invocation -> testRubric(invocation.getArgument(0)));
        when(content.activeErrorTypes("WRITING")).thenReturn(List.of(new ErrorType("GRAMMAR", "Grammar", "GRAMMAR", 1,
                "Fix grammar")));
        Set<LearningSkill> skills = Set.of(LearningSkill.READING, LearningSkill.WRITING);
        when(content.getTopicSequence()).thenReturn(List.of(new Topic(TOPIC, "TREES", "Trees", 955, null, List.of(
                new KnowledgePoint(KP_READING, "TR_R", "Scanning", "PROCEDURE", "READING", "d", true),
                new KnowledgePoint(KP_WRITING, "TR_W", "Opinion", "PROCEDURE", "WRITING", "d", false)),
                null, true, null, skills)));
        when(content.getTopicLessons(TOPIC)).thenReturn(List.of(new LessonSummary(LESSON, TOPIC, "T1", "Trees", null,
                1, List.of(KP_READING, KP_WRITING), List.of(BLOCK), skills)));
        when(content.getLesson(LESSON)).thenReturn(new Lesson(LESSON, TOPIC, "T1", "Trees", null, 1,
                List.of(KP_READING, KP_WRITING), List.of(new Block(BLOCK, "EXERCISE", 1, null, null, null,
                List.of(new Question(BLOCK_QUESTION, 1, "Pick", List.of(new Option("A", "a", 1), new Option("B", "b", 2)),
                        Map.of("type", "CHOICE", "correct", "A"), "Because", List.of(KP_READING))), "EXERCISE")),
                null, skills));
        when(content.lessonPracticeSets(LESSON)).thenReturn(List.of(
                new LessonPracticeSet(READING_SET, READING_VERSION, "TR-R", "Reading", 3, List.of(KP_READING), null,
                        Set.of(LearningSkill.READING)),
                new LessonPracticeSet(WRITING_SET, WRITING_VERSION, "TR-W", "Writing", 1, List.of(KP_WRITING), null,
                        Set.of(LearningSkill.WRITING))));
        when(content.getPackageVersion(READING_VERSION)).thenReturn(new PackageVersion(READING_VERSION, READING_SET,
                "PRACTICE_SET", null, Map.of(), List.of(new Section(UUID.randomUUID(), "Nursery", "READING", null, 1,
                "Passage", READING_ITEMS.stream().map(id -> new Item(id, READING_ITEMS.indexOf(id) + 1, "Pick",
                        List.of(new Option("A", "a", 1), new Option("B", "b", 2)), Map.of("type", "CHOICE", "correct", "A"),
                        "Because", BigDecimal.ONE, List.of(new KnowledgePointMapping(KP_READING, BigDecimal.ONE))))
                        .toList()))));
        when(content.getPackageVersion(WRITING_VERSION)).thenReturn(new PackageVersion(WRITING_VERSION, WRITING_SET,
                "PRACTICE_SET", null, Map.of(), List.of(new Section(UUID.randomUUID(), "Opinion essay", "WRITING", null,
                1, null, List.of(new Item(ESSAY, 1, "Should children learn outdoors?", null,
                Map.of("type", "ESSAY", "task", "TASK_2", "minWords", 250, "passBand", 6.0), "Model essay", null,
                BigDecimal.ONE, List.of(new KnowledgePointMapping(KP_WRITING, BigDecimal.ONE)), null, List.of(),
                ESSAY_QUESTION))))));
        when(content.practiceSetAvailability(anyList(), anyList(), eq(3))).thenReturn(Map.of(KP_READING, 1));
        when(llm.configured()).thenReturn(true);
        when(access.balance()).thenReturn(30L);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenAnswer(invocation -> UUID.randomUUID());
        topics.execute(USER);
        submitExercise.execute(USER, LESSON, BLOCK, new SubmitExerciseCommand(UUID.randomUUID(),
                List.of(new SubmitExerciseCommand.Answer(BLOCK_QUESTION, "A"))));
    }

    @Test
    void anEssayIsGradedAndChargedOnceThenCountsAsWritingWithoutAReviewOrAPracticeRequirement() {
        jdbc.update("DELETE FROM question_attempt_events WHERE user_id = ? AND question_version_id = ?", USER, ESSAY);
        var attempt = startPractice.execute(USER, LESSON, WRITING_SET).attemptId();
        assertEquals("ESSAY_NOT_GRADED", assertThrows(LearningRequestException.class,
                () -> submitPractice.execute(USER, attempt, new SubmitExerciseCommand(UUID.randomUUID(), List.of())))
                .getCode());

        when(llm.completeJson(any(), any())).thenReturn(grade("5.0"));
        UUID request = UUID.randomUUID();
        var essay = sendEssay(USER, attempt, ESSAY, request, TEXT);
        assertEquals("GRADED", essay.status());
        assertFalse(essay.passed());
        assertEquals("Model essay", essay.sampleAnswer());
        assertEquals(essay.submissionId(), sendEssay(USER, attempt, ESSAY, request, TEXT).submissionId());
        verify(access, times(1)).debit(eq(USER), eq(3), eq(essay.submissionId()),
                eq("practice-writing:" + USER + ":" + request), any());
        var view = getPractice.execute(USER, attempt).view();
        assertEquals("GRADED", view.sections().getFirst().essays().getFirst().latestSubmission().status());

        var result = submitPractice.execute(USER, attempt, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));
        assertFalse(result.passed());
        assertEquals(List.of(new PracticeSubmission.SkillScore(LearningSkill.WRITING, 0, 1, 0.0, false)),
                result.skillScores());
        assertTrue(result.reviewsCreated().isEmpty());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE source = 'practice_set' "
                + "AND kp_id = ? AND correct = false", Integer.class, KP_WRITING));
        // The essay is one question event of the submission, and every question event is a day of activity.
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM question_attempt_events WHERE user_id = ? "
                + "AND question_version_id = ? AND source = 'practice_set'", Integer.class, USER, ESSAY));
        assertEquals(PracticeStatus.REQUIRED, practiceSets.execute(USER, LESSON).practiceStatus());

        var reading = startPractice.execute(USER, LESSON, READING_SET).attemptId();
        submitPractice.execute(USER, reading, new SubmitExerciseCommand(UUID.randomUUID(), READING_ITEMS.stream()
                .map(id -> new SubmitExerciseCommand.Answer(id, "A")).toList()));
        assertEquals(PracticeStatus.PASSED, practiceSets.execute(USER, LESSON).practiceStatus());
    }

    @Test
    void essaysNeedPointsAndQuotaAndOnlyEssayItemsAccept() {
        var attempt = startPractice.execute(USER, LESSON, WRITING_SET).attemptId();
        var reading = startPractice.execute(USER, LESSON, READING_SET).attemptId();
        assertEquals("NOT_ESSAY_ITEM", assertThrows(LearningRequestException.class,
                () -> sendEssay(USER, reading, READING_ITEMS.getFirst(), UUID.randomUUID(), TEXT)).getCode());

        when(access.balance()).thenReturn(0L);
        assertEquals("INSUFFICIENT_POINTS", assertThrows(LearningRequestException.class,
                () -> sendEssay(USER, attempt, ESSAY, UUID.randomUUID(), TEXT)).getCode());

        when(access.balance()).thenReturn(30L);
        jdbc.update("INSERT INTO llm_daily_usage (user_id, usage_date, kind, count) VALUES (?, ?, 'writing_grading', ?)",
                USER, LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")), writingSettings.dailyGradingLimit());
        assertEquals("DAILY_LIMIT_REACHED", sendEssay(USER, attempt, ESSAY, UUID.randomUUID(), TEXT).failureCode());
        verify(llm, never()).completeJson(any(), any());
    }

    @Test
    void aPassedEssayReleasesItsPointsOnlyWhenTheDebitSucceeds() {
        var attempt = startPractice.execute(USER, LESSON, WRITING_SET).attemptId();
        when(llm.completeJson(any(), any())).thenReturn(grade("6.5"));
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenThrow(new InsufficientPointsException());
        UUID request = UUID.randomUUID();
        // Graded, but the learner's read cannot pay: the grade stays withheld until a resend pays.
        assertEquals("INSUFFICIENT_POINTS", sendEssay(USER, attempt, ESSAY, request, TEXT).code());

        reset(access);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenAnswer(invocation -> UUID.randomUUID());
        var essay = sendEssay(USER, attempt, ESSAY, request, TEXT);
        assertTrue(essay.passed());
        assertEquals("IELTS_WRITING@1+tplv3", jdbc.queryForObject(
                "SELECT prompt_version FROM lesson_writing_submissions", String.class));
        verify(llm, times(1)).completeJson(any(), any());
        var result = submitPractice.execute(USER, attempt, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));
        assertTrue(result.passed());
    }

    @Test
    void aCountedPracticeEssayRecordsEachCriterionOnItsOwnKnowledgePoint() {
        jdbc.update("DELETE FROM question_attempt_events WHERE user_id = ?", USER);
        jdbc.update("DELETE FROM kp_evidence WHERE user_id = ?", USER);
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithCriterionPoints());
        var attempt = startPractice.execute(USER, LESSON, WRITING_SET).attemptId();
        when(llm.completeJson(any(), any())).thenReturn(gradeWithBands("7.0", "5.5", "6.5", "6.0"));
        var essay = sendEssay(USER, attempt, ESSAY, UUID.randomUUID(), TEXT);
        assertEquals("GRADED", essay.status());

        var result = submitPractice.execute(USER, attempt, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertTrue(result.countedAsEvidence());
        Map<UUID, Boolean> recorded = new HashMap<>();
        jdbc.queryForList("SELECT kp_id, correct FROM kp_evidence WHERE source = 'practice_set' "
                + "AND question_version_id = ?", ESSAY)
                .forEach(row -> recorded.put((UUID) row.get("kp_id"), (Boolean) row.get("correct")));
        assertEquals(Map.of(KP_WRITING, Boolean.TRUE.equals(essay.passed()), TR_KP, true, CC_KP, false, LR_KP, true,
                GRA_KP, true), recorded);
        assertEquals("GRAMMAR", jdbc.queryForObject("SELECT error_code FROM question_attempt_events "
                + "WHERE user_id = ? AND question_version_id = ? AND source = 'practice_set'", String.class, USER, ESSAY));
    }

    @Test
    void aQuestionPointJudgedFailIsRecordedWrongOncePerSubmission() {
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithoutSubKnowledgePoints());
        when(content.getTopicSequence()).thenReturn(List.of(new Topic(TOPIC, "TREES", "Trees", 955, null, List.of(
                new KnowledgePoint(KP_READING, "TR_R", "Scanning", "PROCEDURE", "READING", "d", true),
                new KnowledgePoint(KP_WRITING, "TR_W", "Opinion", "PROCEDURE", "WRITING", "State an opinion", true)),
                null, true, null, Set.of(LearningSkill.READING, LearningSkill.WRITING))));
        var attempt = startPractice.execute(USER, LESSON, WRITING_SET).attemptId();
        when(llm.completeJson(any(), any())).thenReturn(gradeWithBands("7.0", "7.0", "7.0", "7.0")
                .replace("\"focus\":[]", "\"focus\":[],\"judgments\":[{\"code\":\"TR_W\","
                + "\"judgment\":\"FAIL\",\"excerpt\":\"because real examples make lessons memorable\","
                + "\"reason\":\"Nêu rõ quan điểm.\"}]"));
        var essay = sendEssay(USER, attempt, ESSAY, UUID.randomUUID(), TEXT);
        UUID requestId = UUID.randomUUID();

        submitPractice.execute(USER, attempt, new SubmitExerciseCommand(requestId, List.of()));
        submitPractice.execute(USER, attempt, new SubmitExerciseCommand(requestId, List.of()));

        assertTrue(essay.passed(), "the essay passes, yet the point it was judged on is wrong");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE source = 'practice_set' "
                + "AND question_version_id = ? AND kp_id = ? AND correct = false", Integer.class, ESSAY, KP_WRITING));
        assertTrue(essay.grade().studyPoints().stream().anyMatch(point ->
                WritingGrade.StudyPoint.KNOWLEDGE_POINT.equals(point.kind())
                        && KP_WRITING.equals(point.practiceKnowledgePointId())));
        verify(llm, times(1)).completeJson(any(), any());
    }

    @Test
    void aQuestionPointTheModelCouldNotAssessTakesTheResultOfTheWholeEssay() {
        when(content.getActiveRubric(anyString())).thenReturn(rubricWithoutSubKnowledgePoints());
        when(content.getTopicSequence()).thenReturn(List.of(new Topic(TOPIC, "TREES", "Trees", 955, null, List.of(
                new KnowledgePoint(KP_READING, "TR_R", "Scanning", "PROCEDURE", "READING", "d", true),
                new KnowledgePoint(KP_WRITING, "TR_W", "Opinion", "PROCEDURE", "WRITING", "State an opinion", true)),
                null, true, null, Set.of(LearningSkill.READING, LearningSkill.WRITING))));
        var attempt = startPractice.execute(USER, LESSON, WRITING_SET).attemptId();
        when(llm.completeJson(any(), any())).thenReturn(gradeWithBands("7.0", "7.0", "7.0", "7.0")
                .replace("\"focus\":[]", "\"focus\":[],\"judgments\":[{\"code\":\"TR_W\","
                + "\"judgment\":\"NOT_ASSESSED\",\"excerpt\":\"\",\"reason\":\"Chưa đủ dữ liệu.\"}]"));
        var essay = sendEssay(USER, attempt, ESSAY, UUID.randomUUID(), TEXT);

        submitPractice.execute(USER, attempt, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE source = 'practice_set' "
                + "AND question_version_id = ? AND kp_id = ? AND correct = ?", Integer.class, ESSAY, KP_WRITING,
                Boolean.TRUE.equals(essay.passed())));
    }

    @Test
    void weakTaskOneCriteriaCreateOptionalReviewsThatCanBeCompletedWithoutChangingPracticeClearance() {
        configureTaskOneCriteria();
        var before = practiceSets.execute(USER, LESSON).practiceStatus();
        UUID attemptId = startPractice.execute(USER, LESSON, WRITING_SET).attemptId();
        sendEssay(USER, attemptId, ESSAY, UUID.randomUUID(), TEXT);
        UUID requestId = UUID.randomUUID();
        var submission = submitPractice.execute(USER, attemptId, new SubmitExerciseCommand(requestId, List.of()));

        assertTrue(submission.countedAsEvidence());
        Map<UUID, Boolean> recorded = new HashMap<>();
        jdbc.queryForList("SELECT kp_id, correct FROM kp_evidence WHERE user_id=? AND source='practice_set' "
                + "AND question_version_id=?", USER, ESSAY).forEach(row -> recorded.put((UUID) row.get("kp_id"), (Boolean) row.get("correct")));
        assertEquals(Map.of(KP_WRITING, false, TR_KP, true, CC_KP, true, LR_KP, false, GRA_KP, false), recorded);
        var pending = reviewRepository.findPending(USER);
        assertEquals(Set.of(LR_KP, GRA_KP), pending.stream().map(review -> review.knowledgePointId()).collect(java.util.stream.Collectors.toSet()));
        assertTrue(pending.stream().allMatch(review -> !review.blocking() && review.skill() == LearningSkill.WRITING
                && review.triggerKind().equals("WRITING_CRITERION") && review.lessonId().equals(LESSON)));
        var listed = reviewRepository.list(USER, com.ieltspath.learning.domain.review.vo.ReviewStatus.PENDING, LearningSkill.WRITING, 20);
        assertEquals(2, listed.size());
        assertTrue(listed.stream().allMatch(review -> !review.blocking() && review.lessonId().equals(LESSON)));
        assertTrue(reviewRepository.findPracticeByLessons(USER, List.of(LESSON)).isEmpty());
        assertEquals(before, practiceSets.execute(USER, LESSON).practiceStatus());
        assertTrue(practiceSets.execute(USER, LESSON).items().stream().noneMatch(item -> item.status().equals("LOCKED")));

        var weak = basket.execute(USER).weak();
        assertEquals(Set.of(LR_KP, GRA_KP), weak.stream().map(item -> item.knowledgePointId()).collect(java.util.stream.Collectors.toSet()));
        assertTrue(weak.stream().allMatch(item -> item.reviewId() != null && item.reason().equals("WRITING_CRITERION")
                && item.tier().equals("PRIORITY") && item.dueAt() == null));

        submitPractice.execute(USER, attemptId, new SubmitExerciseCommand(requestId, List.of()));
        UUID repeatedAttempt = startPractice.execute(USER, LESSON, WRITING_SET).attemptId();
        sendEssay(USER, repeatedAttempt, ESSAY, UUID.randomUUID(), TEXT);
        assertFalse(submitPractice.execute(USER, repeatedAttempt, new SubmitExerciseCommand(UUID.randomUUID(), List.of()))
                .countedAsEvidence());
        assertEquals(2, reviewRepository.findPending(USER).size());

        // Another counted package may record more evidence, but cannot duplicate either pending point, and an essay on a
        // prompt that already counted adds none of its own.
        UUID anotherPackage = UUID.randomUUID(), anotherVersion = UUID.randomUUID();
        when(content.lessonPracticeSets(LESSON)).thenReturn(List.of(
                new LessonPracticeSet(READING_SET, READING_VERSION, "TR-R", "Reading", 3, List.of(KP_READING), null, Set.of(LearningSkill.READING)),
                new LessonPracticeSet(WRITING_SET, WRITING_VERSION, "TR-W", "Writing", 1, List.of(KP_WRITING), null, Set.of(LearningSkill.WRITING)),
                new LessonPracticeSet(anotherPackage, anotherVersion, "TR-W2", "Writing again", 1, List.of(KP_WRITING), null, Set.of(LearningSkill.WRITING))));
        PackageVersion original = content.getPackageVersion(WRITING_VERSION);
        when(content.getPackageVersion(anotherVersion)).thenReturn(new PackageVersion(anotherVersion, anotherPackage,
                "PRACTICE_SET", null, Map.of(), original.sections()));
        UUID anotherAttempt = startPractice.execute(USER, LESSON, anotherPackage).attemptId();
        sendEssay(USER, anotherAttempt, ESSAY, UUID.randomUUID(), TEXT);
        assertTrue(submitPractice.execute(USER, anotherAttempt, new SubmitExerciseCommand(UUID.randomUUID(), List.of())).countedAsEvidence());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id=? AND trigger_kind='WRITING_CRITERION'", Integer.class, USER));
        assertEquals(5, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id=? AND source='practice_set' "
                + "AND question_version_id=?", Integer.class, USER, ESSAY), "the second package wrote no essay evidence");

        var lrReview = pending.stream().filter(review -> review.knowledgePointId().equals(LR_KP)).findFirst().orElseThrow();
        UUID reviewPackage = UUID.randomUUID(), reviewVersion = UUID.randomUUID();
        List<UUID> reviewQuestions = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        when(content.searchPracticeSets(eq(LR_KP), anyList(), eq(3), eq(1), eq(LESSON)))
                .thenReturn(List.of(new PracticeSet(reviewPackage, reviewVersion, "PS-WCR-LR-A", 3, 3)));
        when(content.getPackageVersion(reviewVersion)).thenReturn(new PackageVersion(reviewVersion, reviewPackage,
                "PRACTICE_SET", null, Map.of(), List.of(new Section(UUID.randomUUID(), "Vocabulary practice", "WRITING", null,
                0, null, reviewQuestions.stream().map(questionId -> new Item(questionId, 0, "Pick", List.of(new Option("A", "Correct", 0)),
                        Map.of("type", "CHOICE", "correct", "A"), "Explanation", BigDecimal.ONE,
                        List.of(new KnowledgePointMapping(LR_KP, BigDecimal.ONE)))).toList()))));
        var opened = startBasketReview.execute(USER, LR_KP);
        assertEquals(lrReview.reviewId(), opened.reviewId());
        assertEquals(reviewPackage, opened.set().packageId());
        assertEquals(opened.set().reviewSetId(), getReview.execute(USER, lrReview.reviewId()).set().reviewSetId());
        verify(content, atLeastOnce()).searchPracticeSets(eq(LR_KP), anyList(), eq(3), eq(1), eq(LESSON));

        var result = submitReview.execute(USER, lrReview.reviewId(), new SubmitReviewCommand(opened.set().reviewSetId(),
                UUID.randomUUID(), reviewQuestions.stream().map(id -> new SubmitExerciseCommand.Answer(id, "A")).toList()));
        assertEquals("DONE", result.reviewStatus());
        // A multiple-choice review of a Writing point completes the review but is no mastery evidence: only writing is.
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id=? AND kp_id=? "
                + "AND source='review_set'", Integer.class, USER, LR_KP));
        assertEquals(before, practiceSets.execute(USER, LESSON).practiceStatus());
        assertTrue(reviewRepository.findPracticeByLessons(USER, List.of(LESSON)).isEmpty());
    }

    private void configureTaskOneCriteria() {
        jdbc.update("DELETE FROM kp_mastery_profiles WHERE user_id=?", USER);
        jdbc.update("DELETE FROM kp_evidence WHERE user_id=?", USER);
        when(content.getTopicSequence()).thenReturn(List.of(new Topic(TOPIC, "TREES", "Trees", 955, null, List.of(
                new KnowledgePoint(KP_READING, "TR_R", "Scanning", "PROCEDURE", "READING", "d", true),
                new KnowledgePoint(KP_WRITING, "TR_W", "Writing", "PROCEDURE", "WRITING", "d", false),
                new KnowledgePoint(TR_KP, "DEMO_WRITING_CRITERION_TA", "Task Achievement", "PROCEDURE", "WRITING", "d", true),
                new KnowledgePoint(CC_KP, "DEMO_WRITING_CRITERION_CC", "Coherence", "PROCEDURE", "WRITING", "d", true),
                new KnowledgePoint(LR_KP, "DEMO_WRITING_CRITERION_LR", "Lexical Resource", "PROCEDURE", "WRITING", "d", true),
                new KnowledgePoint(GRA_KP, "DEMO_WRITING_CRITERION_GRA", "Grammar", "PROCEDURE", "WRITING", "d", true)),
                null, true, null, Set.of(LearningSkill.READING, LearningSkill.WRITING))));
        topics.execute(USER);
        var descriptor = new RubricBandDescriptor(new BigDecimal("5.5"), "Band descriptor");
        Map<String, UUID> points = Map.of("TA", TR_KP, "CC", CC_KP, "LR", LR_KP, "GRA", GRA_KP);
        when(content.getActiveRubric("TASK_1")).thenReturn(new Rubric("IELTS_WRITING", "TASK_1", 1, "source",
                List.of("TA", "CC", "LR", "GRA").stream().map(code -> new RubricCriterion(code, code, "Description", 1,
                        List.of(descriptor), points.get(code))).toList(), List.of()));
        when(content.getPackageVersion(WRITING_VERSION)).thenReturn(new PackageVersion(WRITING_VERSION, WRITING_SET,
                "PRACTICE_SET", null, Map.of(), List.of(new Section(UUID.randomUUID(), "Chart essay", "WRITING", null, 1,
                null, List.of(new Item(ESSAY, 1, "Describe the chart", null,
                Map.of("type", "ESSAY", "task", "TASK_1", "minWords", 150, "passBand", 5.5, "chartFacts", "Values rose from ten to twenty."),
                "Model", null, BigDecimal.ONE, List.of(new KnowledgePointMapping(KP_WRITING, BigDecimal.ONE)), null,
                List.of(new WritingImage("https://example.test/chart.png", "Chart")), ESSAY_QUESTION))))));
        when(content.practiceSetAvailability(anyList(), anyList(), eq(3))).thenReturn(Map.of(LR_KP, 3, GRA_KP, 3));
        when(llm.completeJson(any(), any())).thenReturn("{\"criteria\":[" + bandJson("TA", "5.5") + ","
                + bandJson("CC", "5.5") + "," + bandJson("LR", "5.0") + "," + bandJson("GRA", "4.5")
                + "],\"corrections\":[],\"summary\":\"ok\",\"focus\":[]}");
    }

    private static String gradeWithBands(String tr, String cc, String lr, String gra) {
        return "{\"criteria\":[" + bandJson("TR", tr) + "," + bandJson("CC", cc) + "," + bandJson("LR", lr) + ","
                + bandJson("GRA", gra) + "],\"corrections\":[{\"excerpt\":\"Children learn better outdoors\","
                + "\"suggestion\":\"fix\",\"errorCode\":\"GRAMMAR\"}],\"summary\":\"ok\",\"focus\":[]}";
    }

    private static String bandJson(String code, String band) {
        return "{\"code\":\"%s\",\"band\":%s,\"comment\":\"i\"}".formatted(code, band);
    }

    private static Rubric rubricWithCriterionPoints() {
        var descriptor = new RubricBandDescriptor(new BigDecimal("6.0"), "Band six.");
        Map<String, UUID> points = Map.of("TR", TR_KP, "CC", CC_KP, "LR", LR_KP, "GRA", GRA_KP);
        var criteria = List.of("TR", "CC", "LR", "GRA").stream()
                .map(code -> new RubricCriterion(code, code, "Description", 1, List.of(descriptor), points.get(code)))
                .toList();
        return new Rubric("IELTS_WRITING", "TASK_2", 1, "source", criteria, List.of());
    }

    private static Rubric rubricWithoutSubKnowledgePoints() {
        var descriptor = new RubricBandDescriptor(new BigDecimal("6.0"), "Band six.");
        var criteria = List.of("TR", "CC", "LR", "GRA").stream()
                .map(code -> new RubricCriterion(code, code, "Description", 1, List.of(descriptor))).toList();
        return new Rubric("IELTS_WRITING", "TASK_2", 1, "source", criteria, List.of());
    }

    private static String grade(String band) {
        String criteria = String.join(",", List.of("TR", "CC", "LR", "GRA").stream()
                .map(code -> "{\"code\":\"%s\",\"band\":%s,\"comment\":\"i\"}"
                        .formatted(code, band)).toList());
        return "{\"criteria\":[" + criteria + "],\"corrections\":[],\"summary\":\"ok\",\"focus\":[]}";
    }

    private static Rubric testRubric(String task) {
        var descriptor = new RubricBandDescriptor(new BigDecimal("6.0"), "Band six.");
        var criteria = (task.equals("TASK_1") ? List.of("TA", "CC", "LR", "GRA") : List.of("TR", "CC", "LR", "GRA"))
                .stream().map(code -> new RubricCriterion(code, code, "Description", 1, List.of(descriptor))).toList();
        return new Rubric("IELTS_WRITING", task, 1, "source", criteria, List.of());
    }
    /** What the web does: send the essay, let the grading job run, then read it, which settles a grade still owed. */
    private com.ieltspath.learning.application.writing.result.WritingSubmissionResult sendEssay(UUID user, UUID first, UUID question,
                                                                                    UUID request, String essay) {
        var sent = submitEssay.execute(user, first, question, request, essay);
        if (!"GRADING".equals(sent.status())) return sent;
        writingGradingJob.gradeDue();
        return getWritingSubmission.execute(user, sent.submissionId());
    }

}
