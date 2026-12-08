package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.review.usecase.GetReviewBasketSummaryUseCase;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.service.AiResultEvidenceDrop;
import com.ieltspath.learning.application.staff.service.AiResultReportSettings;
import com.ieltspath.learning.application.staff.service.AiResultReviewEffects;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.usecase.CreateAiResultReportUseCase;
import com.ieltspath.learning.application.staff.usecase.ResolveAiResultReportUseCase;
import com.ieltspath.learning.domain.mastery.repository.MasteryProfileRepository;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.vo.AiResultReportDecision;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.infrastructure.scheduler.RowSeeder;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Accepting a report on PostgreSQL, kind of result by kind of result: which evidence and reviews go, which stay, what the
 * learner's progress looks like afterwards, and how the daily limit and the decision hold under parallel requests.
 */
@Testcontainers(disabledWithoutDocker = true)
class AiResultReportAcceptanceIntegrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    private static final ObjectMapper JSON = Jackson2ObjectMapperBuilder.json().build();
    /** Tables of a learner's progress, XP and rewards that an accepted report must leave as they are. */
    private static final List<String> PROGRESS_TABLES = List.of("xp_ledger", "learner_xp", "learner_streaks",
            "daily_quests", "lesson_practice_passes", "learner_badges", "topic_progress", "course_progress",
            "course_outcomes", "learner_placements", "question_attempt_events");

    private static PGSimpleDataSource source;
    private static JdbcTemplate jdbc;
    private static NamedParameterJdbcTemplate named;
    private static RowSeeder seeder;
    private static JdbcAiResultReportRepository reports;
    private static JdbcStaffInsightRepository staff;
    private static JdbcRewardGrantRepository grants;
    private static JdbcKnowledgeEvidenceRepository evidence;
    private static JdbcReviewItemRepository reviews;
    private static JdbcAssessmentEssayLookup essays;
    private static JdbcAssessmentResultLog results;
    private static JdbcQuestionEventLog events;
    private static JdbcPlacementSpeakingJobStore outbox;
    private static JdbcPracticeAttemptRepository attempts;

    private final SpeakingSubmissionRepository speaking = mock(SpeakingSubmissionRepository.class);
    private final WritingSubmissionRepository writing = mock(WritingSubmissionRepository.class);
    private final MasteryProfileUpdater profiles = mock(MasteryProfileUpdater.class);
    private final ErrorTrapCatalog traps = mock(ErrorTrapCatalog.class);

    @BeforeAll
    static void migrate() {
        source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(source);
        named = new NamedParameterJdbcTemplate(source);
        seeder = new RowSeeder(jdbc);
        reports = new JdbcAiResultReportRepository(named);
        staff = new JdbcStaffInsightRepository(named);
        grants = new JdbcRewardGrantRepository(jdbc);
        evidence = new JdbcKnowledgeEvidenceRepository(jdbc);
        reviews = new JdbcReviewItemRepository(named);
        essays = new JdbcAssessmentEssayLookup(named);
        results = new JdbcAssessmentResultLog(named);
        events = new JdbcQuestionEventLog(named);
        outbox = new JdbcPlacementSpeakingJobStore(jdbc);
        attempts = new JdbcPracticeAttemptRepository(named, JSON);
    }

    private static int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private ResolveAiResultReportUseCase resolver(boolean realLock) {
        var subjects = new AiResultSubjects(writing, speaking, essays, new JdbcPlacementSpeakingJobStore(jdbc), JSON);
        return new ResolveAiResultReportUseCase(realLock ? new JdbcLearnerLock(jdbc) : userId -> { }, reports, subjects,
                new AiResultEvidenceDrop(evidence, attempts, speaking, essays,
                        new com.ieltspath.learning.application.writing.service.WritingMasteryCounting(
                                new JdbcWritingCountedPromptRepository(jdbc))),
                new AiResultReviewEffects(reviews, attempts, events, traps), profiles, grants, staff, outbox, JSON);
    }

    private AiResultReport charged(UUID user, AiResultSubjectType type, UUID subject, int cost, UUID ledger) {
        AiResultReport report = AiResultReport.open(UUID.randomUUID(), user, type, subject,
                AiResultReportReason.WRONG_SCORE, null, cost, ledger, Instant.now(), java.time.Duration.ofHours(72));
        assertThat(reports.insert(report)).isTrue();
        staff.addWorkItem(Queue.EXAMINER, WorkKind.AI_RESULT_REPORT, user, report.id(), "{}");
        return report;
    }

    private void evidenceRow(UUID user, UUID kp, EvidenceSource sourceKind, UUID reference, UUID question) {
        KnowledgeEvidence row = KnowledgeEvidence.of(kp, false, sourceKind, reference);
        evidence.append(user, List.of(question == null ? row : row.forQuestion(question)));
    }

    private boolean stored(UUID user, UUID reference) {
        return count("SELECT count(*) FROM kp_evidence WHERE user_id = ? AND source_reference_id = ?", user, reference) == 1;
    }

    private UUID practiceAttempt(UUID user, UUID submitRequest) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO practice_attempts (id, user_id, lesson_id, skill, skills, package_id, package_version_id, "
                + "submitted_at, request_id) VALUES (?, ?, ?, 'WRITING', ARRAY['WRITING'], ?, ?, now(), ?)", id, user,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), submitRequest);
        return id;
    }

    private UUID review(UUID user, UUID kp, String trigger, boolean blocking, String status, UUID submission,
                        UUID attempt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind, "
                        + "blocking, stage, source_submission_id, source_attempt_id) "
                        + "VALUES (?, ?, ?, ?, ?, 'WRITING', ?, ?, 'THEORY', ?, ?)", id, user, kp, UUID.randomUUID(), status,
                trigger, blocking, submission, attempt);
        return id;
    }

    private String statusOf(UUID review) {
        return jdbc.queryForObject("SELECT status FROM review_items WHERE id = ?", String.class, review);
    }

    private boolean blocking(UUID review) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT blocking FROM review_items WHERE id = ?", Boolean.class,
                review));
    }

    private UUID kpOf(UUID review) {
        return jdbc.queryForObject("SELECT knowledge_point_id FROM review_items WHERE id = ?", UUID.class, review);
    }

    /** One row in every progress table of the learner, so a change to any of them shows. */
    private void seedProgress(UUID user) {
        String badge = jdbc.queryForObject("SELECT code FROM badges ORDER BY code LIMIT 1", String.class);
        for (String table : PROGRESS_TABLES) {
            if (table.equals("question_attempt_events")) continue;
            if (table.equals("learner_badges")) seeder.insert(table, Map.of("user_id", user, "badge_code", badge));
            else seeder.insert(table, Map.of("user_id", user));
        }
    }

    private Map<String, String> snapshot(UUID user) {
        Map<String, String> state = new LinkedHashMap<>();
        for (String table : PROGRESS_TABLES) {
            state.put(table, jdbc.queryForObject("SELECT count(*) || ':' || coalesce(md5(string_agg(t::text, '|' ORDER BY "
                    + "t::text)), '') FROM " + table + " t WHERE t.user_id = ?", String.class, user));
        }
        return state;
    }

    // ---- S2, S3: refunds -------------------------------------------------------------------------------------------

    @Test
    void acceptingTheScoreOfAChargedFreeWritingRefundsItsPointsAndHasNothingToDrop() {
        UUID user = UUID.randomUUID();
        UUID ledger = UUID.randomUUID();
        WritingSubmission essay = AiResultReportFixtures.freeEssay(user, AiResultReportFixtures.prompt(UUID.randomUUID(),
                List.of(UUID.randomUUID())), AiResultReportFixtures.grade(UUID.randomUUID()), 3, ledger);
        when(writing.findOwned(essay.id(), user)).thenReturn(Optional.of(essay));
        AiResultReport report = charged(user, AiResultSubjectType.WRITING_SUBMISSION, essay.id(), 3, ledger);

        var view = resolver(false).execute(UUID.randomUUID(), report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã xem lại");

        assertThat(view.refundedPoints()).isEqualTo(3);
        assertThat(jdbc.queryForMap("SELECT id, user_id, amount, reason, reference_id, status FROM reward_grants "
                + "WHERE user_id = ?", user)).containsEntry("id", ResolveAiResultReportUseCase.refundGrantId(report.id()))
                .containsEntry("amount", 3).containsEntry("reason", "AI_GRADING_REFUND")
                .containsEntry("reference_id", ledger.toString()).containsEntry("status", "PENDING");
        assertThat(count("SELECT count(*) FROM kp_evidence WHERE user_id = ?", user)).isZero();
        verify(profiles, never()).rebuild(any(), any());
        assertThat(ResolveAiResultReportUseCase.refundGrantId(report.id()).version()).isEqualTo(5);
    }

    @Test
    void acceptingTheScoreOfAPremiumGradingWithNoPointsChargedQueuesNoRefund() {
        UUID user = UUID.randomUUID();
        WritingSubmission essay = AiResultReportFixtures.freeEssay(user, AiResultReportFixtures.prompt(UUID.randomUUID(),
                List.of()), AiResultReportFixtures.grade(), 0, null);
        when(writing.findOwned(essay.id(), user)).thenReturn(Optional.of(essay));
        AiResultReport report = charged(user, AiResultSubjectType.WRITING_SUBMISSION, essay.id(), 0, null);

        var view = resolver(false).execute(UUID.randomUUID(), report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã ghi nhận");

        assertThat(view.refundedPoints()).isZero();
        assertThat(view.status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ?", user)).isZero();
    }

    // ---- S6, S9: a Practice essay ---------------------------------------------------------------------------------

    @Test
    void acceptingTheScoreOfAPracticeEssayTakesBackOnlyThatQuestionsEvidenceAndReleasesOnlyItsOwnBlockingReviews() {
        UUID user = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        UUID attempt = practiceAttempt(user, request);
        UUID otherAttempt = practiceAttempt(user, UUID.randomUUID());
        UUID essayQuestion = UUID.randomUUID();
        UUID otherQuestion = UUID.randomUUID();
        UUID passedQuestion = UUID.randomUUID();
        UUID essayOnly = UUID.randomUUID();
        UUID shared = UUID.randomUUID();
        UUID otherOnly = UUID.randomUUID();
        UUID trap = UUID.randomUUID();
        UUID ledger = UUID.randomUUID();
        WritingSubmission essay = AiResultReportFixtures.practiceEssay(user, attempt, AiResultReportFixtures.prompt(
                essayQuestion, List.of(essayOnly, shared)), AiResultReportFixtures.grade(), 3, ledger);
        when(writing.findOwned(essay.id(), user)).thenReturn(Optional.of(essay));
        when(traps.load()).thenReturn(new com.ieltspath.learning.domain.mastery.vo.ErrorTraps(Map.of(), Map.of(), Map.of()));
        // The evidence the attempt wrote, and evidence that must stay.
        UUID ownPractice = LessonEvidenceReference.forPracticeSet(request, essayQuestion, essayOnly);
        UUID ownShared = LessonEvidenceReference.forPracticeSet(request, essayQuestion, shared);
        UUID ownTrap = LessonEvidenceReference.forPracticeSet(request, essayQuestion, trap);
        UUID otherQuestionRow = LessonEvidenceReference.forPracticeSet(request, otherQuestion, shared);
        UUID otherAttemptRow = LessonEvidenceReference.forPracticeSet(UUID.randomUUID(), essayQuestion, essayOnly);
        evidenceRow(user, essayOnly, EvidenceSource.PRACTICE_SET, ownPractice, essayQuestion);
        evidenceRow(user, shared, EvidenceSource.PRACTICE_SET, ownShared, essayQuestion);
        evidenceRow(user, trap, EvidenceSource.ERROR_TRAP, ownTrap, essayQuestion);
        evidenceRow(user, shared, EvidenceSource.PRACTICE_SET, otherQuestionRow, otherQuestion);
        evidenceRow(user, essayOnly, EvidenceSource.PRACTICE_SET, otherAttemptRow, essayQuestion);
        // What the attempt answered: the essay failed, another question failed on a shared point, one passed.
        events.append(List.of(
                QuestionAttemptEvent.of(user, essayQuestion, List.of(essayOnly, shared), false, null, null,
                        QuestionEventSource.PRACTICE_SET, request, true),
                QuestionAttemptEvent.of(user, otherQuestion, List.of(shared, otherOnly), false, null, null,
                        QuestionEventSource.PRACTICE_SET, request, true),
                QuestionAttemptEvent.of(user, passedQuestion, List.of(otherOnly), true, null, null,
                        QuestionEventSource.PRACTICE_SET, request, true)));
        // The reviews the attempt made blocking, and the optional one the essay's grade raised.
        UUID ownReview = review(user, essayOnly, "PRACTICE", true, "PENDING", null, attempt);
        UUID sharedReview = review(user, shared, "PRACTICE", true, "PENDING", null, attempt);
        UUID otherFailedReview = review(user, otherOnly, "PRACTICE", true, "PENDING", null, attempt);
        UUID otherAttemptReview = review(user, UUID.randomUUID(), "PRACTICE", true, "PENDING", null, otherAttempt);
        UUID criterionReview = review(user, UUID.randomUUID(), "WRITING_CRITERION", false, "PENDING", essay.id(), null);
        UUID doneCriterionReview = review(user, UUID.randomUUID(), "WRITING_CRITERION", false, "DONE", essay.id(), null);
        seedProgress(user);
        Map<String, String> before = snapshot(user);
        AiResultReport report = charged(user, AiResultSubjectType.WRITING_SUBMISSION, essay.id(), 3, ledger);

        resolver(false).execute(UUID.randomUUID(), report.id(), AiResultReportDecision.ACCEPT, AiResultReportFault.SCORE,
                "Đã xem lại");

        // Evidence: only that question's rows of that attempt are gone.
        assertThat(stored(user, ownPractice)).isFalse();
        assertThat(stored(user, ownShared)).isFalse();
        assertThat(stored(user, ownTrap)).isFalse();
        assertThat(stored(user, otherQuestionRow)).isTrue();
        assertThat(stored(user, otherAttemptRow)).isTrue();
        verify(profiles).rebuild(user, Set.of(essayOnly, shared, trap));
        // Reviews: the essay's own point stops blocking and stays pending; shared and other failed points keep blocking.
        assertThat(statusOf(ownReview)).isEqualTo("PENDING");
        assertThat(blocking(ownReview)).isFalse();
        assertThat(jdbc.queryForObject("SELECT unblocked_at IS NOT NULL FROM review_items WHERE id = ?", Boolean.class,
                ownReview)).isTrue();
        assertThat(kpOf(ownReview)).isEqualTo(essayOnly);
        assertThat(blocking(sharedReview)).isTrue();
        assertThat(blocking(otherFailedReview)).isTrue();
        assertThat(blocking(otherAttemptReview)).isTrue();
        assertThat(statusOf(criterionReview)).isEqualTo("CANCELLED");
        assertThat(statusOf(doneCriterionReview)).isEqualTo("DONE");
        assertThat(statusOf(sharedReview)).isEqualTo("PENDING");
        // The released review stays in the basket as an unblocked review.
        assertThat(reviews.findPending(user)).filteredOn(pending -> pending.reviewId().equals(ownReview)).singleElement()
                .satisfies(pending -> {
                    assertThat(pending.blocking()).isFalse();
                    assertThat(pending.unblocked()).isTrue();
                });
        // S9: nothing of the learner's progress, XP, streak, quests, Practice pass or question events moved.
        assertThat(snapshot(user)).isEqualTo(before);
        assertThat(count("SELECT count(*) FROM question_attempt_events WHERE user_id = ?", user)).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ? AND reason = 'AI_GRADING_REFUND'", user))
                .isEqualTo(1);
    }

    @Test
    void acceptingForTheFeedbackOfAPracticeEssayLeavesItsBlockingReviewsAndEvidenceAsTheyAre() {
        UUID user = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        UUID attempt = practiceAttempt(user, request);
        UUID question = UUID.randomUUID();
        UUID point = UUID.randomUUID();
        WritingSubmission essay = AiResultReportFixtures.practiceEssay(user, attempt, AiResultReportFixtures.prompt(
                question, List.of(point)), AiResultReportFixtures.grade(), 3, UUID.randomUUID());
        when(writing.findOwned(essay.id(), user)).thenReturn(Optional.of(essay));
        UUID row = LessonEvidenceReference.forPracticeSet(request, question, point);
        evidenceRow(user, point, EvidenceSource.PRACTICE_SET, row, question);
        events.append(List.of(QuestionAttemptEvent.of(user, question, List.of(point), false, null, null,
                QuestionEventSource.PRACTICE_SET, request, true)));
        UUID blockingReview = review(user, point, "PRACTICE", true, "PENDING", null, attempt);
        AiResultReport report = charged(user, AiResultSubjectType.WRITING_SUBMISSION, essay.id(), 3, UUID.randomUUID());

        resolver(false).execute(UUID.randomUUID(), report.id(), AiResultReportDecision.ACCEPT, AiResultReportFault.FEEDBACK,
                "Nhận xét chưa phù hợp");

        assertThat(stored(user, row)).isTrue();
        assertThat(blocking(blockingReview)).isTrue();
        verify(profiles, never()).rebuild(any(), any());
        assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ?", user)).isEqualTo(1);
    }

    // ---- S7: Practice Speaking -------------------------------------------------------------------------------------

    @Test
    void acceptingTheScoreOfAPracticeSpeakingTakesBackItsEvidenceAndCancelsItsCriterionAndTrapReviews() {
        UUID user = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        UUID attempt = practiceAttempt(user, request);
        UUID question = UUID.randomUUID();
        UUID otherQuestion = UUID.randomUUID();
        UUID spokenPoint = UUID.randomUUID();
        UUID trap = UUID.randomUUID();
        UUID parent = UUID.randomUUID();
        UUID legacyTrap = UUID.randomUUID();
        UUID legacyParent = UUID.randomUUID();
        UUID unrelatedParent = UUID.randomUUID();
        UUID ledger = UUID.randomUUID();
        SpeakingSubmission submission = AiResultReportFixtures.speaking(user, attempt, SpeakingSubmissionStatus.GRADED, 5,
                ledger, question);
        when(speaking.findOwned(submission.id(), user)).thenReturn(Optional.of(submission));
        when(speaking.findLatestForAttempt(user, attempt)).thenReturn(Optional.of(submission));
        when(traps.load()).thenReturn(new com.ieltspath.learning.domain.mastery.vo.ErrorTraps(Map.of(),
                Map.of(trap, parent, legacyTrap, legacyParent), Map.of()));
        UUID spoken = LessonEvidenceReference.forPracticeSet(request, question, spokenPoint);
        UUID spokenTrap = LessonEvidenceReference.forPracticeSet(request, question, trap);
        UUID legacySpokenTrap = LessonEvidenceReference.forPracticeSet(request, question, legacyTrap);
        UUID objective = LessonEvidenceReference.forPracticeSet(request, otherQuestion, spokenPoint);
        evidenceRow(user, spokenPoint, EvidenceSource.LESSON_SPEAKING, spoken, question);
        evidenceRow(user, trap, EvidenceSource.ERROR_TRAP, spokenTrap, question);
        evidenceRow(user, legacyTrap, EvidenceSource.ERROR_TRAP, legacySpokenTrap, question);
        evidenceRow(user, spokenPoint, EvidenceSource.PRACTICE_SET, objective, otherQuestion);
        UUID criterionReview = review(user, UUID.randomUUID(), "SPEAKING_CRITERION", false, "PENDING", submission.id(), null);
        UUID doneCriterionReview = review(user, UUID.randomUUID(), "SPEAKING_CRITERION", false, "DONE", submission.id(), null);
        UUID trapReview = review(user, parent, "ERROR_PATTERN", false, "PENDING", null, attempt);
        UUID legacyTrapReview = review(user, legacyParent, "ERROR_PATTERN", false, "PENDING", null, null);
        UUID unrelatedTrapReview = review(user, unrelatedParent, "ERROR_PATTERN", false, "PENDING", null, attempt);
        UUID blockingPractice = review(user, spokenPoint, "PRACTICE", true, "PENDING", null, attempt);
        AiResultReport report = charged(user, AiResultSubjectType.SPEAKING_SUBMISSION, submission.id(), 5, ledger);

        var view = resolver(false).execute(UUID.randomUUID(), report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã xem lại");

        assertThat(view.refundedPoints()).isEqualTo(5);
        assertThat(stored(user, spoken)).isFalse();
        assertThat(stored(user, spokenTrap)).isFalse();
        assertThat(stored(user, legacySpokenTrap)).isFalse();
        assertThat(stored(user, objective)).isTrue();
        verify(profiles).rebuild(user, Set.of(spokenPoint, trap, legacyTrap));
        assertThat(statusOf(criterionReview)).isEqualTo("CANCELLED");
        assertThat(statusOf(doneCriterionReview)).isEqualTo("DONE");
        assertThat(statusOf(trapReview)).isEqualTo("CANCELLED");
        // A trap review made before attempts were remembered cannot be traced to this grading, so it stays.
        assertThat(statusOf(legacyTrapReview)).isEqualTo("PENDING");
        assertThat(statusOf(unrelatedTrapReview)).isEqualTo("PENDING");
        // A recorded answer never made a Practice review, so none is released.
        assertThat(blocking(blockingPractice)).isTrue();
    }

    // ---- S8: an assessment essay -----------------------------------------------------------------------------------

    private record AssessmentSeed(UUID user, UUID attemptId, UUID resultId, UUID attemptItemId, UUID essayQuestion,
                                  UUID essayItemResult, UUID objectiveItemResult, UUID sharedPoint, UUID essayPoint) {}

    private AssessmentSeed seedAssessment() throws Exception {
        UUID user = UUID.randomUUID();
        var seed = new AssessmentSeed(user, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        events.append(List.of(
                new QuestionAttemptEvent(user, seed.essayQuestion(), List.of(seed.sharedPoint(), seed.essayPoint()), false,
                        null, null, null, null, QuestionEventSource.ASSESSMENT, seed.essayItemResult(), seed.attemptId(),
                        true, null),
                new QuestionAttemptEvent(user, UUID.randomUUID(), List.of(seed.sharedPoint()), true, null, null, null, null,
                        QuestionEventSource.ASSESSMENT, seed.objectiveItemResult(), seed.attemptId(), true, null)));
        results.recordVersion(user, seed.attemptId(), 1, seed.resultId());
        evidence.append(user, List.of(
                KnowledgeEvidence.assessment(seed.sharedPoint(), false, LessonEvidenceReference.forAssessment(
                        seed.resultId(), 1, seed.essayItemResult(), seed.sharedPoint()), seed.attemptId(), 1),
                KnowledgeEvidence.assessment(seed.essayPoint(), false, LessonEvidenceReference.forAssessment(
                        seed.resultId(), 1, seed.essayItemResult(), seed.essayPoint()), seed.attemptId(), 1),
                KnowledgeEvidence.assessment(seed.sharedPoint(), true, LessonEvidenceReference.forAssessment(
                        seed.resultId(), 1, seed.objectiveItemResult(), seed.sharedPoint()), seed.attemptId(), 1)));
        var request = new EssayGradingRequestedV1(UUID.randomUUID(), EssayGradingRequestedV1.EVENT_TYPE, Instant.now(),
                EssayGradingRequestedV1.SOURCE, new EssayGradingRequestedV1.Data(seed.attemptId(), user, List.of(
                new EssayGradingRequestedV1.Item(seed.attemptItemId(), seed.essayQuestion(), "Some people think...",
                        "TASK_2", 250, new BigDecimal("6.0"), null, List.of(seed.sharedPoint(), seed.essayPoint()),
                        "My topic test essay"))));
        TestEssayGrade grade = new TestEssayGrade(seed.attemptItemId(), "TASK_2", 120, false, "My topic test essay",
                AiResultReportFixtures.grade(seed.essayPoint()), null);
        jdbc.update("INSERT INTO essay_grading_jobs (event_id, attempt_id, user_id, payload, status, result, completed_at) "
                        + "VALUES (?, ?, ?, CAST(? AS jsonb), 'GRADED', CAST(? AS jsonb), now())", request.eventId(),
                seed.attemptId(), user, JSON.writeValueAsString(request), JSON.writeValueAsString(List.of(grade)));
        return seed;
    }

    @Test
    void acceptingTheScoreOfAnAssessmentEssayRemovesOnlyItsItemEvidenceAndLeavesTestProgressAndRefundsNothing()
            throws Exception {
        AssessmentSeed seed = seedAssessment();
        seedProgress(seed.user());
        Map<String, String> before = snapshot(seed.user());
        AiResultReport report = charged(seed.user(), AiResultSubjectType.ASSESSMENT_ESSAY, seed.attemptItemId(), 0, null);

        var view = resolver(false).execute(UUID.randomUUID(), report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã xem lại");

        assertThat(stored(seed.user(), LessonEvidenceReference.forAssessment(seed.resultId(), 1, seed.essayItemResult(),
                seed.sharedPoint()))).isFalse();
        assertThat(stored(seed.user(), LessonEvidenceReference.forAssessment(seed.resultId(), 1, seed.essayItemResult(),
                seed.essayPoint()))).isFalse();
        assertThat(stored(seed.user(), LessonEvidenceReference.forAssessment(seed.resultId(), 1,
                seed.objectiveItemResult(), seed.sharedPoint()))).isTrue();
        verify(profiles).rebuild(seed.user(), Set.of(seed.sharedPoint(), seed.essayPoint()));
        // Topic completion, course score, placement band and every other progress row are as they were.
        assertThat(snapshot(seed.user())).isEqualTo(before);
        assertThat(view.refundedPoints()).isZero();
        assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ?", seed.user())).isZero();
        assertThat(jdbc.queryForObject("SELECT payload ->> 'attemptId' FROM placement_speaking_outbox "
                + "WHERE payload ->> 'reportId' = ? AND event_type = 'AiResultReportResolved.v1'", String.class, report.id().toString()))
                .isEqualTo(seed.attemptId().toString());
    }

    // ---- C5: an assessment essay can be reported ------------------------------------------------------------------

    @Test
    void anAssessmentEssayGradedByLearningCanBeReportedByItsOwnerOnly() throws Exception {
        AssessmentSeed seed = seedAssessment();
        var create = new CreateAiResultReportUseCase(userId -> { }, new AiResultSubjects(writing, speaking, essays, new JdbcPlacementSpeakingJobStore(jdbc), JSON),
                reports, staff, outbox, JSON, AiResultReportSettings.defaults());

        var view = create.execute(seed.user(), AiResultSubjectType.ASSESSMENT_ESSAY, seed.attemptItemId(),
                AiResultReportReason.WRONG_SCORE, "Band thấp quá");

        assertThat(view.status()).isEqualTo(AiResultReportStatus.PENDING);
        assertThat(view.subjectType()).isEqualTo(AiResultSubjectType.ASSESSMENT_ESSAY);
        assertThat(count("SELECT count(*) FROM work_items WHERE kind = 'AI_RESULT_REPORT' AND subject_ref = ? "
                + "AND queue = 'EXAMINER' AND status = 'OPEN'", view.id())).isEqualTo(1);
        org.junit.jupiter.api.Assertions.assertThrows(AiResultReportException.class, () -> create.execute(
                UUID.randomUUID(), AiResultSubjectType.ASSESSMENT_ESSAY, seed.attemptItemId(),
                AiResultReportReason.WRONG_SCORE, null));
    }

    // ---- S11: two parallel resolutions ----------------------------------------------------------------------------

    @Test
    void twoResolutionsAtOnceDecideTheReportOnceAndRefundOnce() throws Exception {
        UUID user = UUID.randomUUID();
        UUID ledger = UUID.randomUUID();
        WritingSubmission essay = AiResultReportFixtures.freeEssay(user, AiResultReportFixtures.prompt(UUID.randomUUID(),
                List.of()), AiResultReportFixtures.grade(), 3, ledger);
        when(writing.findOwned(essay.id(), user)).thenReturn(Optional.of(essay));
        AiResultReport report = charged(user, AiResultSubjectType.WRITING_SUBMISSION, essay.id(), 3, ledger);
        var resolve = resolver(true);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> outcomes = new ArrayList<>();
            for (AiResultReportFault fault : List.of(AiResultReportFault.SCORE, AiResultReportFault.FEEDBACK)) {
                outcomes.add(pool.submit(() -> {
                    start.await();
                    try {
                        transactions.execute(status -> resolve.execute(UUID.randomUUID(), report.id(),
                                AiResultReportDecision.ACCEPT, fault, "Đã xem lại"));
                        return "RESOLVED";
                    } catch (AiResultReportException refused) {
                        return refused.getStatus() + ":" + refused.getDetails().get("code");
                    }
                }));
            }
            start.countDown();
            List<String> outcome = new ArrayList<>();
            for (Future<String> future : outcomes) outcome.add(future.get());

            assertThat(outcome).containsExactlyInAnyOrder("RESOLVED", "409:AI_RESULT_REPORT_RESOLVED");
            assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ?", user)).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM placement_speaking_outbox WHERE payload ->> 'reportId' = ? "
                    + "AND event_type = 'AiResultReportResolved.v1'", report.id().toString())).isEqualTo(1);
            assertThat(reports.findById(report.id()).orElseThrow().status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- C12, C13: the daily limit ---------------------------------------------------------------------------------

    private AiResultSubjects reportableSubjects(UUID user, List<UUID> ids) {
        var subjects = mock(AiResultSubjects.class);
        for (UUID id : ids) {
            WritingSubmission essay = AiResultReportFixtures.freeEssay(user, AiResultReportFixtures.prompt(UUID.randomUUID(),
                    List.of()), AiResultReportFixtures.grade(), 0, null).gradedAt(Instant.now());
            when(subjects.find(user, AiResultSubjectType.WRITING_SUBMISSION, id))
                    .thenReturn(Optional.of(new com.ieltspath.learning.application.staff.service.ReportedResult.Writing(essay)));
        }
        return subjects;
    }

    private void sentReport(UUID user, Instant createdAt) {
        AiResultReport report = AiResultReport.open(UUID.randomUUID(), user, AiResultSubjectType.WRITING_SUBMISSION,
                UUID.randomUUID(), AiResultReportReason.OFFENSIVE, null, 0, null, createdAt, java.time.Duration.ofHours(72));
        assertThat(reports.insert(report)).isTrue();
    }

    @Test
    void theSixthReportInADayIsRefusedAndAReportOlderThanADayDoesNotCount() {
        UUID user = UUID.randomUUID();
        Instant now = Instant.now();
        sentReport(user, now.minus(Duration.ofHours(25)));
        for (int index = 1; index <= 4; index++) sentReport(user, now.minus(Duration.ofHours(index)));
        UUID fifth = UUID.randomUUID();
        UUID sixth = UUID.randomUUID();
        var create = new CreateAiResultReportUseCase(new JdbcLearnerLock(jdbc), reportableSubjects(user, List.of(fifth, sixth)),
                reports, staff, outbox, JSON, AiResultReportSettings.defaults());
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));

        // Four in the last 24 hours and one 25 hours old: the fifth passes.
        var fifthView = transactions.execute(status -> create.execute(user, AiResultSubjectType.WRITING_SUBMISSION, fifth,
                AiResultReportReason.OFFENSIVE, null));
        assertThat(fifthView.status()).isEqualTo(AiResultReportStatus.PENDING);

        // Five in the last 24 hours: the sixth is refused with the limit.
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(AiResultReportException.class,
                () -> transactions.execute(status -> create.execute(user, AiResultSubjectType.WRITING_SUBMISSION, sixth,
                        AiResultReportReason.OFFENSIVE, null)))).satisfies(error -> {
            assertThat(error.getStatus()).isEqualTo(429);
            assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_REPORT_LIMIT");
            assertThat(error.getMessage()).isEqualTo("Bạn đã gửi 5 báo cáo trong 24 giờ qua. Hãy thử lại sau.");
        });
        assertThat(reports.countSentSince(user, now.minus(Duration.ofHours(24)))).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM ai_result_reports WHERE user_id = ?", user)).isEqualTo(6);
    }

    @Test
    void twoReportsAtOnceWhenFourExistLetExactlyOnePass() throws Exception {
        UUID user = UUID.randomUUID();
        Instant now = Instant.now();
        for (int index = 1; index <= 4; index++) sentReport(user, now.minus(Duration.ofHours(index)));
        UUID firstResult = UUID.randomUUID();
        UUID secondResult = UUID.randomUUID();
        var create = new CreateAiResultReportUseCase(new JdbcLearnerLock(jdbc),
                reportableSubjects(user, List.of(firstResult, secondResult)), reports, staff, outbox, JSON,
                AiResultReportSettings.defaults());
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> outcomes = new ArrayList<>();
            for (UUID id : List.of(firstResult, secondResult)) {
                outcomes.add(pool.submit(() -> {
                    start.await();
                    try {
                        transactions.execute(status -> create.execute(user, AiResultSubjectType.WRITING_SUBMISSION, id,
                                AiResultReportReason.OFFENSIVE, null));
                        return "CREATED";
                    } catch (AiResultReportException refused) {
                        return refused.getStatus() + ":" + refused.getDetails().get("code");
                    }
                }));
            }
            start.countDown();
            List<String> outcome = new ArrayList<>();
            for (Future<String> future : outcomes) outcome.add(future.get());

            assertThat(outcome).containsExactlyInAnyOrder("CREATED", "429:AI_RESULT_REPORT_LIMIT");
            assertThat(count("SELECT count(*) FROM ai_result_reports WHERE user_id = ?", user)).isEqualTo(5);
            assertThat(count("SELECT count(*) FROM work_items WHERE subject_user_id = ? AND kind = 'AI_RESULT_REPORT'",
                    user)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- S14: a cancelled review counts for nothing -----------------------------------------------------------------

    @Test
    void aCancelledReviewIsNotCountedAsRequiredPendingDoneOrSkippedAnywhere() {
        UUID user = UUID.randomUUID();
        UUID essay = UUID.randomUUID();
        UUID lesson = UUID.randomUUID();
        UUID requiredReview = review(user, UUID.randomUUID(), "ASSESSMENT", true, "PENDING", null, null);
        UUID optionalReview = review(user, UUID.randomUUID(), "WRITING_CRITERION", false, "PENDING", essay, null);
        UUID doneReview = review(user, UUID.randomUUID(), "PRACTICE", false, "DONE", null, null);
        UUID skippedReview = review(user, UUID.randomUUID(), "PRACTICE", false, "SKIPPED", null, null);
        var profileStore = mock(MasteryProfileRepository.class);
        var summary = new GetReviewBasketSummaryUseCase(profileStore, reviews);
        assertThat(summary.execute(user).required()).isEqualTo(1);
        UUID course = UUID.randomUUID();
        seeder.insert("remediation_flags", Map.of("user_id", user, "course_id", course, "kind", "MID_COURSE",
                "review_ids", "{" + optionalReview + "}"));
        var flags = new JdbcRemediationFlagRepository(named);
        assertThat(flags.findByCourse(user, course)).singleElement().satisfies(flag -> assertThat(flag.open()).isTrue());

        reviews.cancelOptionalCriterionReviewsFrom(user, essay);

        assertThat(reviews.findPending(user)).extracting(pending -> pending.reviewId()).containsExactly(requiredReview);
        assertThat(summary.execute(user).required()).isEqualTo(1);
        assertThat(reviews.list(user, com.ieltspath.learning.domain.review.vo.ReviewStatus.PENDING, null, 10))
                .extracting(entry -> entry.reviewId()).containsExactly(requiredReview);
        assertThat(reviews.list(user, com.ieltspath.learning.domain.review.vo.ReviewStatus.DONE, null, 10))
                .extracting(entry -> entry.reviewId()).containsExactly(doneReview);
        assertThat(reviews.list(user, com.ieltspath.learning.domain.review.vo.ReviewStatus.SKIPPED, null, 10))
                .extracting(entry -> entry.reviewId()).containsExactly(skippedReview);
        assertThat(reviews.list(user, com.ieltspath.learning.domain.review.vo.ReviewStatus.CANCELLED, null, 10))
                .extracting(entry -> entry.reviewId()).containsExactly(optionalReview);
        assertThat(reviews.findForTopic(user, List.of(lesson)).pending()).extracting(pending -> pending.reviewId())
                .containsExactly(requiredReview);
        // A flag waiting on a review that was cancelled is no longer waiting for it.
        assertThat(flags.findByCourse(user, course)).singleElement().satisfies(flag -> assertThat(flag.open()).isFalse());
    }
}
