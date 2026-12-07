package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.learning.application.writing.command.HumanReviewResult;
import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePointMapping;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.RubricCriterion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.application.practice.usecase.ApplySpeakingExaminerResultUseCase;
import com.ieltspath.learning.application.curriculum.usecase.CompleteLessonUseCase;
import com.ieltspath.learning.application.speaking.usecase.CreateLessonSpeakingSubmissionUseCase;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.speaking.usecase.SpeakingExaminerReviewUseCase;
import com.ieltspath.learning.application.practice.usecase.StartPracticeAttemptUseCase;
import com.ieltspath.learning.application.practice.usecase.SubmitPracticeAttemptUseCase;
import com.ieltspath.learning.application.speaking.usecase.UploadSpeakingRecordingUseCase;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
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

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * A recorded answer of a lesson's practice set graded by an examiner reaches mastery the way an AI grade does, on a real
 * database: record, send to the examiner, the examiner's finished review arrives as an event, and submitting the attempt turns
 * the four criterion bands into evidence for their points. Only the outside services are replaced; every use case and table is
 * the real one.
 */
@SpringBootTest(properties = {"spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false", "management.health.rabbit.enabled=false",
        "learning.messaging.consumer-enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway",
        "learning.speaking.enabled=true", "learning.speaking.job-delay-ms=3600000", "learning.speaking.wake-on-submit=false"})
@Testcontainers(disabledWithoutDocker = true)
class SpeakingExaminerLessonIntegrationTest {
    @Container static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");
    private static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @MockitoBean LearningContentClient content;
    @MockitoBean AccessClient access;
    @MockitoBean ObjectStorage storage;
    @MockitoBean HumanReviewClient client;

    @Autowired JdbcTemplate jdbc;
    @Autowired CompleteLessonUseCase completeLesson;
    @Autowired StartPracticeAttemptUseCase startAttempt;
    @Autowired CreateLessonSpeakingSubmissionUseCase createForAttempt;
    @Autowired com.ieltspath.learning.application.speaking.usecase.CreateSpeakingSubmissionUseCase createFree;
    @Autowired UploadSpeakingRecordingUseCase upload;
    @Autowired SpeakingExaminerReviewUseCase examinerReview;
    @Autowired ApplySpeakingExaminerResultUseCase applyResult;
    @Autowired SubmitPracticeAttemptUseCase submitAttempt;
    @Autowired RefreshLearningTopicsUseCase topics;

    private static final UUID USER = UUID.randomUUID();
    private static final UUID EXAMINER = UUID.randomUUID();
    private static final UUID TOPIC = UUID.randomUUID();
    private static final UUID LESSON = UUID.randomUUID();
    private static final UUID PACKAGE = UUID.randomUUID();
    private static final UUID VERSION = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final UUID QUESTION = UUID.randomUUID();
    private static final UUID KP = UUID.randomUUID();
    private static final UUID TRAP = UUID.randomUUID();
    private static final UUID FC = UUID.randomUUID(), LR = UUID.randomUUID(), GRA = UUID.randomUUID(), PR = UUID.randomUUID();

    @BeforeEach
    void seed() {
        jdbc.execute("""
                TRUNCATE speaking_examiner_outcomes, speaking_human_review_requests, speaking_recordings, speaking_analyses,
                speaking_grading_contexts, speaking_submissions, kp_evidence, lesson_progress, topic_progress,
                knowledge_point_catalog, kp_mastery_profiles, question_attempt_events, review_items, llm_daily_usage,
                practice_attempts RESTART IDENTITY CASCADE
                """);
        reset(content, access, storage, client);
        // The criterion points and the trap point belong to the topic but to no lesson, as in the course.
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(TOPIC, "SPEAKING",
                "Speaking", 900, null, List.of(kp(KP), kp(FC), kp(LR), kp(GRA), kp(PR),
                new LearningContentClient.KnowledgePoint(TRAP, "TRAP_SPK_NO_REASON", "Trap", "PROCEDURE", "SPEAKING", "", false,
                        null, null, KP, "SPK_NO_REASON")), LearningSkill.SPEAKING, true)));
        when(content.getTopicLessons(TOPIC)).thenReturn(List.of(new LearningContentClient.LessonSummary(LESSON, TOPIC,
                "S55-1", "Part 1", null, 1, List.of(KP), List.of())));
        LearningContentClientTestSupport.stubLessonAccessSummaries(content);
        Item item = new Item(QUESTION, 1, "Describe what you usually do at weekends.", null,
                Map.of("type", "SPEAKING", "durationSeconds", 60, "passBand", 5.5), "Answer, then a reason.", "Hint",
                BigDecimal.ONE, List.of(new KnowledgePointMapping(KP, BigDecimal.ONE)));
        when(content.getLesson(LESSON)).thenReturn(new LearningContentClient.Lesson(LESSON, TOPIC, "S55-1", "Part 1", null, 1,
                List.of(KP), List.of(), LearningSkill.SPEAKING));
        when(content.lessonPracticeSets(LESSON)).thenReturn(List.of(new LearningContentClient.LessonPracticeSet(PACKAGE,
                VERSION, "SPK-REC-1", "Nói Part 1", 1, List.of(KP), null, Set.of(LearningSkill.SPEAKING))));
        when(content.getPackageVersion(VERSION)).thenReturn(new PackageVersion(VERSION, PACKAGE, "PRACTICE_SET", TOPIC, Map.of(),
                List.of(new Section(SECTION, "Speak", "SPEAKING", null, 1, null, List.of(item)))));
        when(content.practiceSetAvailability(anyList(), anyList(), eq(3))).thenAnswer(invocation ->
                invocation.<List<UUID>>getArgument(0).stream().collect(java.util.stream.Collectors.toMap(p -> p, p -> 3)));
        // The trap point's parent has a set with trap questions, so a weak trap point can leave an optional review.
        when(content.searchPracticeSets(eq(KP), anyList(), eq(3), eq(1), any(), eq("SPK_NO_REASON"))).thenReturn(List.of(
                new LearningContentClient.PracticeSet(UUID.randomUUID(), UUID.randomUUID(), "TRAP_SET", 3, 3, null, null, 2)));
        when(content.getActiveRubric("SPEAKING")).thenReturn(new LearningContentClient.Rubric("SPEAKING_V1", "SPEAKING", 1, "",
                List.of(new RubricCriterion("FC", "Fluency", "", 1, List.of(), FC),
                        new RubricCriterion("LR", "Lexical", "", 2, List.of(), LR),
                        new RubricCriterion("GRA", "Grammar", "", 3, List.of(), GRA),
                        new RubricCriterion("PR", "Pronunciation", "", 4, List.of(), PR)), List.of()));
        topics.execute(USER);
        when(access.premium()).thenReturn(true);
        when(client.consumeCredit(any())).thenReturn(new HumanReviewClient.CreditCharge(2, true));
    }

    /** The learner records the answer for an examiner and sends it; returns [attemptId, submissionId, reviewId]. */
    private UUID[] sentToExaminer() {
        completeLesson.execute(USER, LESSON);
        UUID attempt = startAttempt.execute(USER, LESSON, PACKAGE).attemptId();
        UUID submission = createForAttempt.execute(USER, attempt, UUID.randomUUID(), true, SpeakingGradingMode.EXAMINER).id();
        upload.execute(USER, submission, QUESTION, "audio/wav", wav(), 10_000);
        UUID review = UUID.randomUUID();
        when(client.createSpeakingReview(any())).thenReturn(review);
        examinerReview.send(USER, submission, EXAMINER);
        return new UUID[] {attempt, submission, review};
    }

    private HumanReviewResult graded(UUID review, UUID submission, String fc, String lr, String gra, String pr) {
        return graded(review, submission, fc, lr, gra, pr, List.of());
    }

    private HumanReviewResult graded(UUID review, UUID submission, String fc, String lr, String gra, String pr,
                                     List<HumanReviewResult.ErrorCount> errors) {
        return new HumanReviewResult(UUID.randomUUID(), USER, review, submission, List.of(
                new HumanReviewResult.Criterion("FC", new BigDecimal(fc)), new HumanReviewResult.Criterion("LR", new BigDecimal(lr)),
                new HumanReviewResult.Criterion("GRA", new BigDecimal(gra)), new HumanReviewResult.Criterion("PR", new BigDecimal(pr))),
                errors);
    }

    private long evidenceRows(String source) {
        return jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id = ? AND source = ?", Long.class, USER, source);
    }

    private com.ieltspath.learning.domain.practice.vo.PracticeSubmission submit(UUID attempt) {
        return submitAttempt.execute(USER, attempt, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));
    }

    private Boolean evidenceOf(UUID point, String source) {
        return jdbc.queryForObject("SELECT correct FROM kp_evidence WHERE user_id = ? AND kp_id = ? AND source = ?",
                Boolean.class, USER, point, source);
    }

    private static void assertRejected(Runnable call, int status, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(LearningRequestException.class, exception -> {
            assertThat(exception.getStatus()).isEqualTo(status);
            assertThat(exception.getCode()).isEqualTo(code);
        });
    }

    @Test
    void theExaminersGradeIsEvidenceForEachCriterionPointAsSoonAsTheyGradeAndTheAttemptAddsTheQuestionsOwnPoint() {
        UUID[] ids = sentToExaminer();

        assertRejected(() -> submit(ids[0]), 409, "SPEAKING_NOT_GRADED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id = ?", Long.class, USER)).isZero();

        assertThat(applyResult.execute(graded(ids[2], ids[1], "4.5", "6.5", "6.5", "6.5"))).isTrue();

        // Written when the examiner grades, before the learner submits the attempt, as an examiner's essay grade is.
        assertThat(evidenceOf(FC, "human_review")).isFalse();
        assertThat(evidenceOf(LR, "human_review")).isTrue();
        assertThat(evidenceOf(GRA, "human_review")).isTrue();
        assertThat(evidenceOf(PR, "human_review")).isTrue();
        assertThat(evidenceRows("lesson_speaking")).as("the question's own point waits for the attempt").isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kp_mastery_profiles WHERE user_id = ? AND knowledge_point_id = ?",
                Long.class, USER, FC)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id = ? AND knowledge_point_id = ? "
                + "AND trigger_kind = 'SPEAKING_CRITERION' AND blocking = false AND status = 'PENDING'", Long.class, USER, FC))
                .as("only the weak criterion leaves an optional review").isEqualTo(1L);

        var submitted = submit(ids[0]);

        assertThat(submitted.countedAsEvidence()).isTrue();
        assertThat(submitted.passed()).as("the mean 6.0 reaches the pass band 5.5").isTrue();
        assertThat(evidenceOf(KP, "lesson_speaking")).isTrue();
        assertThat(evidenceRows("lesson_speaking")).as("the attempt adds nothing for the criteria").isEqualTo(1L);
        assertThat(evidenceRows("human_review")).as("and does not write them again").isEqualTo(4L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id = ? AND trigger_kind = 'SPEAKING_CRITERION'",
                Long.class, USER)).as("nor review them again").isEqualTo(1L);
    }

    @Test
    void theErrorCodesTheExaminerChoseAreEvidenceAgainstTheirTrapPointsAndLeaveAnOptionalReviewWhenTheyGrade() {
        UUID[] ids = sentToExaminer();
        applyResult.execute(graded(ids[2], ids[1], "6.5", "6.5", "6.5", "6.5", List.of(
                new HumanReviewResult.ErrorCount("SPK_NO_REASON", 2), new HumanReviewResult.ErrorCount("SPK_NOT_IN_CATALOG", 1),
                new HumanReviewResult.ErrorCount("TENSE", 3))));

        // Kept as the errors an AI grade keeps, and a code of another skill is dropped before it is kept.
        assertThat(jdbc.queryForList("SELECT e->>'code' FROM speaking_examiner_outcomes, jsonb_array_elements(signals->'errors') e",
                String.class)).containsExactly("SPK_NO_REASON", "SPK_NOT_IN_CATALOG");

        assertThat(evidenceOf(TRAP, "error_trap")).isFalse();
        assertThat(evidenceRows("error_trap")).as("once per trap point; nothing for an unknown code or another skill's").isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id = ? AND knowledge_point_id = ? "
                + "AND trigger_kind = 'ERROR_PATTERN' AND blocking = false AND status = 'PENDING'", Long.class, USER, KP))
                .isEqualTo(1L);

        submit(ids[0]);

        assertThat(evidenceRows("error_trap")).as("submitting does not count the marked error again").isEqualTo(1L);
    }

    @Test
    void aGradeWithoutErrorCodesWritesNoTrapEvidence() {
        UUID[] ids = sentToExaminer();
        applyResult.execute(graded(ids[2], ids[1], "6.5", "6.5", "6.5", "6.5"));

        submit(ids[0]);

        assertThat(evidenceRows("error_trap")).isZero();
        assertThat(evidenceRows("human_review")).isEqualTo(4L);
        assertThat(evidenceRows("lesson_speaking")).isEqualTo(1L);
    }

    @Test
    void aBandUnderThePassBandIsWeakEvidenceAndFailsTheAttempt() {
        UUID[] ids = sentToExaminer();
        applyResult.execute(graded(ids[2], ids[1], "4.5", "4.5", "4.5", "4.5"));

        assertThat(evidenceOf(PR, "human_review")).isFalse();

        var submitted = submit(ids[0]);

        assertThat(submitted.passed()).isFalse();
        assertThat(evidenceOf(KP, "lesson_speaking")).isFalse();
    }

    @Test
    void theSameGradeAgainWritesTheEvidenceOnce() {
        UUID[] ids = sentToExaminer();
        HumanReviewResult result = graded(ids[2], ids[1], "4.5", "6.5", "6.5", "6.5", List.of(
                new HumanReviewResult.ErrorCount("SPK_NO_REASON", 1)));

        applyResult.execute(result);
        applyResult.execute(result);

        assertThat(evidenceRows("human_review")).isEqualTo(4L);
        assertThat(evidenceRows("error_trap")).isEqualTo(1L);
    }

    @Test
    void aRedoOfASetAlreadyHandedInIsGradedButWritesNoEvidenceAndMakesNoReview() {
        UUID[] first = sentToExaminer();
        applyResult.execute(graded(first[2], first[1], "6.5", "6.5", "6.5", "6.5"));
        submit(first[0]);
        long humanBefore = evidenceRows("human_review");
        long reviewsBefore = jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id = ?", Long.class, USER);

        UUID[] redo = sentToExaminer();
        applyResult.execute(graded(redo[2], redo[1], "4.5", "4.5", "4.5", "4.5", List.of(
                new HumanReviewResult.ErrorCount("SPK_NO_REASON", 2))));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM speaking_examiner_outcomes WHERE user_id = ?", Long.class, USER))
                .as("the grade of the redo is kept for the learner").isEqualTo(2L);
        assertThat(evidenceRows("human_review")).as("but writes no criterion evidence").isEqualTo(humanBefore);
        assertThat(evidenceRows("error_trap")).as("nor trap evidence").isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id = ?", Long.class, USER))
                .as("nor a review").isEqualTo(reviewsBefore);

        var submitted = submit(redo[0]);

        assertThat(submitted.countedAsEvidence()).isFalse();
        assertThat(evidenceRows("lesson_speaking")).as("the set's own point was counted the first time only").isEqualTo(1L);
    }

    @Test
    void theSameEventAgainChangesNothing() {
        UUID[] ids = sentToExaminer();
        HumanReviewResult result = graded(ids[2], ids[1], "6.5", "6.5", "6.5", "6.5");

        assertThat(applyResult.execute(result)).isTrue();
        assertThat(applyResult.execute(result)).isTrue();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM speaking_examiner_outcomes", Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT overall_band FROM speaking_examiner_outcomes", BigDecimal.class))
                .isEqualByComparingTo("6.5");
    }

    @Test
    void aReviewThatIsNotOfASpeakingAnswerIsLeftToTheWritingPath() {
        sentToExaminer();

        assertThat(applyResult.execute(graded(UUID.randomUUID(), UUID.randomUUID(), "6.5", "6.5", "6.5", "6.5"))).isFalse();
    }

    @Test
    void aReviewNamingAnotherAnswerThanTheOneItWasAskedForIsRefused() {
        UUID[] ids = sentToExaminer();

        assertThatThrownBy(() -> applyResult.execute(graded(ids[2], UUID.randomUUID(), "6.5", "6.5", "6.5", "6.5")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM speaking_examiner_outcomes", Long.class)).isZero();
    }

    @Test
    void anotherAnswerIsRefusedWhileTheExaminerHasThisOneAndOnceTheyHaveGradedIt() {
        UUID[] ids = sentToExaminer();
        when(client.fetchReview(ids[2], USER)).thenReturn(new HumanReviewClient.Review(ids[2], "PENDING", null, null, null, null,
                null, EXAMINER));

        assertRejected(() -> createForAttempt.execute(USER, ids[0], UUID.randomUUID(), true), 409, "EXAMINER_REVIEW_PENDING");
        assertRejected(() -> createForAttempt.execute(USER, ids[0], UUID.randomUUID(), true, SpeakingGradingMode.EXAMINER),
                409, "EXAMINER_REVIEW_PENDING");

        applyResult.execute(graded(ids[2], ids[1], "6.5", "6.5", "6.5", "6.5"));

        assertRejected(() -> createForAttempt.execute(USER, ids[0], UUID.randomUUID(), true), 409, "SPEAKING_ALREADY_GRADED");
    }

    @Test
    void aCancelledRequestFreesTheAttemptForANewAnswer() {
        UUID[] ids = sentToExaminer();
        when(client.fetchReview(ids[2], USER)).thenReturn(new HumanReviewClient.Review(ids[2], "CANCELLED", null, null, null,
                null, null, EXAMINER));

        UUID again = createForAttempt.execute(USER, ids[0], UUID.randomUUID(), true, SpeakingGradingMode.EXAMINER).id();

        assertThat(again).isNotEqualTo(ids[1]);
    }

    @Test
    void anExaminerAnswerNeedsPremium() {
        when(access.premium()).thenReturn(false);
        completeLesson.execute(USER, LESSON);
        UUID attempt = startAttempt.execute(USER, LESSON, PACKAGE).attemptId();

        assertRejected(() -> createForAttempt.execute(USER, attempt, UUID.randomUUID(), true, SpeakingGradingMode.EXAMINER),
                403, "PREMIUM_REQUIRED");
    }

    @Test
    void anExaminerAnswerOfFreeSpeakingPracticeRecordsNothingForMastery() {
        UUID submission = createFree.execute(USER, UUID.randomUUID(), VERSION, List.of(), true, SpeakingGradingMode.EXAMINER).id();
        upload.execute(USER, submission, QUESTION, "audio/wav", wav(), 10_000);
        UUID review = UUID.randomUUID();
        when(client.createSpeakingReview(any())).thenReturn(review);
        examinerReview.send(USER, submission, EXAMINER);

        assertThat(applyResult.execute(graded(review, submission, "6.5", "6.5", "6.5", "6.5"))).isTrue();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM speaking_examiner_outcomes", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id = ?", Long.class, USER)).isZero();
    }

    private static LearningContentClient.KnowledgePoint kp(UUID id) {
        return new LearningContentClient.KnowledgePoint(id, "KP", "Knowledge point", "PROCEDURE", "SPEAKING", null, false);
    }

    /** A 16 kHz, 16-bit, mono WAV of a tenth of a second: what the browser sends. */
    private static byte[] wav() {
        int dataBytes = 3200;
        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes()).putInt(36 + dataBytes).put("WAVE".getBytes())
                .put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1).putInt(16000)
                .putInt(32000).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt(dataBytes);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(header.array());
        out.writeBytes(new byte[dataBytes]);
        return out.toByteArray();
    }
}
