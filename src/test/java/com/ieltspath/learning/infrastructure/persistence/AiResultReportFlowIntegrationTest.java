package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.learning.AiResultReportResolvedV1;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore.OutboxEvent;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportPage;
import com.ieltspath.learning.application.staff.service.AiResultEvidenceDrop;
import com.ieltspath.learning.application.staff.service.AiResultReportSettings;
import com.ieltspath.learning.application.staff.service.AiResultReviewEffects;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.service.ReportedResult;
import com.ieltspath.learning.application.staff.usecase.CreateAiResultReportUseCase;
import com.ieltspath.learning.application.staff.usecase.ListAiResultReportsUseCase;
import com.ieltspath.learning.application.staff.usecase.ResolveAiResultReportUseCase;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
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
import java.util.List;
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
 * The AI result report flow on PostgreSQL: the learner's list and its daily count, the grading time the age limit reads,
 * what accepting for the score or for the feedback changes and what it leaves, the event written to the outbox, and the
 * limit holding when two requests arrive at once.
 */
@Testcontainers(disabledWithoutDocker = true)
class AiResultReportFlowIntegrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    private static final ObjectMapper JSON = Jackson2ObjectMapperBuilder.json().build();
    private static PGSimpleDataSource source;
    private static JdbcTemplate jdbc;
    private static NamedParameterJdbcTemplate named;
    private static JdbcAiResultReportRepository reports;
    private static JdbcStaffInsightRepository staff;
    private static JdbcRewardGrantRepository grants;
    private static JdbcKnowledgeEvidenceRepository evidence;
    private static JdbcReviewItemRepository reviews;
    private static JdbcAssessmentEssayLookup essays;
    private static JdbcQuestionEventLog events;
    private static JdbcPlacementSpeakingJobStore outbox;
    private static JdbcWritingSubmissionRepository writingStore;

    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final SpeakingSubmissionRepository speaking = mock(SpeakingSubmissionRepository.class);
    private final WritingSubmissionRepository writing = mock(WritingSubmissionRepository.class);
    private final MasteryProfileUpdater profiles = mock(MasteryProfileUpdater.class);

    @BeforeAll
    static void migrate() {
        source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(source);
        named = new NamedParameterJdbcTemplate(source);
        reports = new JdbcAiResultReportRepository(named);
        staff = new JdbcStaffInsightRepository(named);
        grants = new JdbcRewardGrantRepository(jdbc);
        evidence = new JdbcKnowledgeEvidenceRepository(jdbc);
        reviews = new JdbcReviewItemRepository(named);
        essays = new JdbcAssessmentEssayLookup(named);
        events = new JdbcQuestionEventLog(named);
        outbox = new JdbcPlacementSpeakingJobStore(jdbc);
        writingStore = new JdbcWritingSubmissionRepository(jdbc, JSON);
    }

    private static int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private AiResultReport insertReport(UUID user, AiResultSubjectType type, UUID subject, Instant createdAt, int cost,
                                        UUID ledger) {
        AiResultReport report = AiResultReport.open(UUID.randomUUID(), user, type, subject,
                AiResultReportReason.WRONG_SCORE, null, cost, ledger, createdAt, java.time.Duration.ofHours(72));
        assertThat(reports.insert(report)).isTrue();
        return report;
    }

    // ---- the daily count -------------------------------------------------------------------------------------------

    @Test
    void theDailyCountIsTheRollingWindowOfOneLearnersReportsWhateverTheirStatus() {
        UUID user = UUID.randomUUID();
        Instant now = Instant.now();
        insertReport(user, AiResultSubjectType.WRITING_SUBMISSION, UUID.randomUUID(), now.minus(Duration.ofHours(23))
                .minus(Duration.ofMinutes(59)), 0, null);
        insertReport(user, AiResultSubjectType.WRITING_SUBMISSION, UUID.randomUUID(), now.minus(Duration.ofHours(24))
                .minus(Duration.ofMinutes(1)), 0, null);
        AiResultReport decided = insertReport(user, AiResultSubjectType.SPEAKING_SUBMISSION, UUID.randomUUID(),
                now.minusSeconds(60), 0, null);
        decided.dismiss(UUID.randomUUID(), "Điểm hợp lý", now);
        reports.saveResolution(decided);
        insertReport(UUID.randomUUID(), AiResultSubjectType.WRITING_SUBMISSION, UUID.randomUUID(), now, 0, null);

        assertThat(reports.countSentSince(user, now.minus(Duration.ofHours(24)))).isEqualTo(2);
        assertThat(reports.countSentSince(user, now.minus(Duration.ofHours(25)))).isEqualTo(3);
        assertThat(reports.countSentSince(UUID.randomUUID(), now.minus(Duration.ofHours(48)))).isZero();
    }

    // ---- the learner's list ----------------------------------------------------------------------------------------

    private UUID writingEssayWithStem(UUID user, String stem) {
        WritingSubmission essay = WritingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "My essay", 260, new com.ieltspath.learning.domain.writing.vo.EssayPrompt(UUID.randomUUID(), stem,
                        "TASK_2", 250, new BigDecimal("6.0"), null, null, List.of(), List.of(UUID.randomUUID())), 3,
                Instant.now());
        writingStore.save(essay);
        return essay.id();
    }

    private UUID speakingWithTitle(UUID user, String title) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO speaking_submissions (id, user_id, request_id, package_version_id, scope, status, "
                + "point_cost, consent_at, created_at, updated_at, prompt_snapshot) "
                + "VALUES (?, ?, ?, ?, 'FULL', 'ABANDONED', 5, now(), now(), now(), CAST(? AS jsonb))", id, user,
                UUID.randomUUID(), UUID.randomUUID(), title == null ? "{}" : "{\"title\":\"" + title + "\"}");
        return id;
    }

    private UUID assessmentEssayWithStem(UUID user, String stem) throws Exception {
        UUID attemptItem = UUID.randomUUID();
        var request = new com.ieltspath.events.assessment.EssayGradingRequestedV1(UUID.randomUUID(),
                com.ieltspath.events.assessment.EssayGradingRequestedV1.EVENT_TYPE, Instant.now(),
                com.ieltspath.events.assessment.EssayGradingRequestedV1.SOURCE,
                new com.ieltspath.events.assessment.EssayGradingRequestedV1.Data(UUID.randomUUID(), user, List.of(
                        new com.ieltspath.events.assessment.EssayGradingRequestedV1.Item(attemptItem, UUID.randomUUID(),
                                stem, "TASK_2", 250, new BigDecimal("6.0"), null, List.of(), "An essay"))));
        jdbc.update("INSERT INTO essay_grading_jobs (event_id, attempt_id, user_id, payload, status, completed_at) "
                        + "VALUES (?, ?, ?, CAST(? AS jsonb), 'GRADED', now())", request.eventId(), request.data().attemptId(),
                user, JSON.writeValueAsString(request));
        return attemptItem;
    }

    @Test
    void theListIsPaginatedNewestFirstOnlyTheLearnersOwnAndCarriesEachQuestionPreview() throws Exception {
        UUID user = UUID.randomUUID();
        Instant now = Instant.now();
        String longStem = "Some people think that " + "x".repeat(300);
        UUID essay = writingEssayWithStem(user, "  The chart shows the number of visitors.  ");
        UUID spoken = speakingWithTitle(user, "IELTS Speaking Full Test 3");
        UUID assessment = assessmentEssayWithStem(user, longStem);
        UUID vanished = UUID.randomUUID();
        AiResultReport oldest = insertReport(user, AiResultSubjectType.WRITING_SUBMISSION, essay,
                now.minusSeconds(400), 3, UUID.randomUUID());
        AiResultReport second = insertReport(user, AiResultSubjectType.SPEAKING_SUBMISSION, spoken, now.minusSeconds(300),
                5, UUID.randomUUID());
        AiResultReport third = insertReport(user, AiResultSubjectType.ASSESSMENT_ESSAY, assessment, now.minusSeconds(200),
                0, null);
        AiResultReport newest = insertReport(user, AiResultSubjectType.WRITING_SUBMISSION, vanished, now.minusSeconds(100),
                0, null);
        newest.accept(UUID.randomUUID(), AiResultReportFault.FEEDBACK, "Nhận xét chưa phù hợp", now);
        reports.saveResolution(newest);
        AiResultReport someoneElses = insertReport(UUID.randomUUID(), AiResultSubjectType.WRITING_SUBMISSION,
                UUID.randomUUID(), now, 0, null);
        var list = new ListAiResultReportsUseCase(reports);

        AiResultReportPage first = list.execute(user, 0, 3);
        AiResultReportPage rest = list.execute(user, 1, 3);

        assertThat(first.items()).extracting(item -> item.report().id()).containsExactly(newest.id(), third.id(),
                second.id());
        assertThat(first.hasNext()).isTrue();
        assertThat(first.page()).isZero();
        assertThat(first.size()).isEqualTo(3);
        assertThat(rest.items()).extracting(item -> item.report().id()).containsExactly(oldest.id());
        assertThat(rest.hasNext()).isFalse();
        assertThat(first.items().get(0).report().status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(first.items().get(0).report().fault()).isEqualTo(AiResultReportFault.FEEDBACK);
        assertThat(first.items().get(0).promptPreview()).isNull();
        // Only a test essay names its Assessment attempt.
        assertThat(first.items().get(0).attemptId()).isNull();
        assertThat(first.items().get(1).attemptId()).isEqualTo(jdbc.queryForObject(
                "SELECT attempt_id FROM essay_grading_jobs WHERE payload -> 'data' -> 'items' -> 0 ->> 'attempt_item_id' = ?",
                UUID.class, assessment.toString()));
        assertThat(first.items().get(2).attemptId()).isNull();
        assertThat(rest.items().get(0).attemptId()).isNull();
        assertThat(first.items().get(1).promptPreview()).hasSize(160).startsWith("Some people think that x").endsWith("…");
        assertThat(first.items().get(2).promptPreview()).isEqualTo("IELTS Speaking Full Test 3");
        assertThat(rest.items().get(0).promptPreview()).isEqualTo("The chart shows the number of visitors.");
        assertThat(first.items()).extracting(item -> item.report().id()).doesNotContain(someoneElses.id());
        assertThat(list.execute(UUID.randomUUID(), 0, 20).items()).isEmpty();
    }

    @Test
    void aPageOfReportsOfEveryKindIsReadWithOneStatement() throws Exception {
        UUID user = UUID.randomUUID();
        Instant now = Instant.now();
        for (int index = 0; index < 8; index++) {
            insertReport(user, AiResultSubjectType.WRITING_SUBMISSION, writingEssayWithStem(user, "Question " + index),
                    now.minusSeconds(100 + index), 3, UUID.randomUUID());
            insertReport(user, AiResultSubjectType.SPEAKING_SUBMISSION, speakingWithTitle(user, "Test " + index),
                    now.minusSeconds(200 + index), 5, UUID.randomUUID());
            insertReport(user, AiResultSubjectType.ASSESSMENT_ESSAY, assessmentEssayWithStem(user, "Essay " + index),
                    now.minusSeconds(300 + index), 0, null);
        }
        var counting = new StatementCountingDataSource(source);
        var listing = new ListAiResultReportsUseCase(new JdbcAiResultReportRepository(
                new NamedParameterJdbcTemplate(counting)));

        AiResultReportPage page = listing.execute(user, 0, 20);

        assertThat(page.items()).hasSize(20).allSatisfy(item -> assertThat(item.promptPreview()).isNotNull());
        assertThat(page.hasNext()).isTrue();
        assertThat(counting.statements()).isEqualTo(1);
    }

    @Test
    void thePreviewOfAnOldSpeakingSubmissionWithoutATitleIsEmptyAndAPageIsOneQuery() {
        UUID user = UUID.randomUUID();
        UUID untitled = speakingWithTitle(user, null);
        insertReport(user, AiResultSubjectType.SPEAKING_SUBMISSION, untitled, Instant.now(), 5, UUID.randomUUID());

        var items = reports.findByUser(user, 10, 0);

        assertThat(items).singleElement().satisfies(item -> assertThat(item.promptPreview()).isNull());
    }

    // ---- the grading time the age limit reads ---------------------------------------------------------------------

    @Test
    void anEssayKnowsWhenItBecameGradedAndAnAssessmentEssayWhenItsJobFinished() throws Exception {
        UUID user = UUID.randomUUID();
        WritingSubmission essay = WritingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "My essay", 260, AiResultReportFixtures.prompt(UUID.randomUUID(),
                        List.of(UUID.randomUUID())), 3, Instant.now());
        writingStore.save(essay);
        assertThat(writingStore.findOwned(essay.id(), user).orElseThrow().gradedAt()).isNull();

        Instant before = Instant.now().minusSeconds(1);
        essay.recordGrade(AiResultReportFixtures.grade(UUID.randomUUID()));
        essay.markGraded(UUID.randomUUID());
        assertThat(writingStore.save(essay)).isTrue();

        assertThat(writingStore.findOwned(essay.id(), user).orElseThrow().gradedAt())
                .isBetween(before.minusSeconds(60), Instant.now().plusSeconds(60));
        UUID attemptItem = assessmentEssayWithStem(user, "Stem");
        assertThat(essays.find(user, attemptItem).orElseThrow().completedAt())
                .isBetween(before.minusSeconds(60), Instant.now().plusSeconds(60));
    }

    // ---- accepting and dismissing, end to end ---------------------------------------------------------------------

    private record Seed(UUID user, WritingSubmission essay, AiResultReport report, UUID taskPoint, UUID criterionPoint,
                        UUID review, UUID doneReview, UUID ledger) {}

    /** A graded lesson essay with its evidence, an optional review it raised, a charged report and its work item. */
    private Seed seedReportedEssay() {
        UUID user = UUID.randomUUID();
        UUID taskPoint = UUID.randomUUID();
        UUID criterionPoint = UUID.randomUUID();
        UUID ledger = UUID.randomUUID();
        WritingSubmission essay = AiResultReportFixtures.lessonEssay(user,
                AiResultReportFixtures.prompt(UUID.randomUUID(), List.of(taskPoint)),
                AiResultReportFixtures.grade(criterionPoint), 3, ledger);
        evidence.append(user, List.of(
                KnowledgeEvidence.of(taskPoint, false, EvidenceSource.LESSON_WRITING,
                        LessonEvidenceReference.forWriting(essay.id(), taskPoint)),
                KnowledgeEvidence.of(criterionPoint, false, EvidenceSource.LESSON_WRITING,
                        LessonEvidenceReference.forWriting(essay.id(), criterionPoint))));
        UUID review = UUID.randomUUID();
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind, "
                + "blocking, stage, source_submission_id) VALUES (?, ?, ?, ?, 'PENDING', 'WRITING', 'WRITING_CRITERION', "
                + "FALSE, 'PRACTICE', ?)", review, user, criterionPoint, UUID.randomUUID(), essay.id());
        UUID doneReview = UUID.randomUUID();
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind, "
                + "blocking, stage, source_submission_id) VALUES (?, ?, ?, ?, 'DONE', 'WRITING', 'WRITING_CRITERION', "
                + "FALSE, 'PRACTICE', ?)", doneReview, user, UUID.randomUUID(), UUID.randomUUID(), essay.id());
        AiResultReport report = insertReport(user, AiResultSubjectType.WRITING_SUBMISSION, essay.id(), Instant.now(), 3,
                ledger);
        staff.addWorkItem(Queue.EXAMINER, WorkKind.AI_RESULT_REPORT, user, report.id(), "{}");
        when(writing.findOwned(essay.id(), user)).thenReturn(Optional.of(essay));
        return new Seed(user, essay, report, taskPoint, criterionPoint, review, doneReview, ledger);
    }

    private ResolveAiResultReportUseCase resolver() {
        var subjects = new AiResultSubjects(writing, speaking, essays, new JdbcPlacementSpeakingJobStore(jdbc), JSON);
        return new ResolveAiResultReportUseCase(userId -> { }, reports, subjects,
                new AiResultEvidenceDrop(evidence, attempts, speaking, essays,
                        new com.ieltspath.learning.application.writing.service.WritingMasteryCounting(
                                new JdbcWritingCountedPromptRepository(jdbc))),
                new AiResultReviewEffects(reviews, attempts, events, mock(com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog.class)), profiles, grants, staff, outbox, JSON);
    }

    private int evidenceRows(Seed seed) {
        return count("SELECT count(*) FROM kp_evidence WHERE user_id = ?", seed.user());
    }

    private String reviewStatus(Seed seed) {
        return jdbc.queryForObject("SELECT status FROM review_items WHERE id = ?", String.class, seed.review());
    }

    private AiResultReportResolvedV1 storedEvent(Seed seed) throws Exception {
        String payload = jdbc.queryForObject("SELECT payload::text FROM placement_speaking_outbox WHERE id = ? "
                + "AND event_type = ? AND published_at IS NULL", String.class,
                ResolveAiResultReportUseCase.resolvedEventId(seed.report().id()), AiResultReportResolvedV1.EVENT_TYPE);
        return JSON.readValue(payload, AiResultReportResolvedV1.class);
    }

    private String workItemStatus(Seed seed) {
        return jdbc.queryForObject("SELECT status FROM work_items WHERE subject_ref = ?", String.class,
                seed.report().id());
    }

    @Test
    void acceptingForTheScoreTakesBackTheEvidenceCancelsTheReviewRefundsAndTellsTheLearner() throws Exception {
        Seed seed = seedReportedEssay();

        var view = resolver().execute(UUID.randomUUID(), seed.report().id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã xem lại bài");

        assertThat(view.status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(view.fault()).isEqualTo(AiResultReportFault.SCORE);
        assertThat(evidenceRows(seed)).isZero();
        verify(profiles).rebuild(seed.user(), Set.of(seed.taskPoint(), seed.criterionPoint()));
        assertThat(reviewStatus(seed)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT status FROM review_items WHERE id = ?", String.class, seed.doneReview()))
                .isEqualTo("DONE");
        assertThat(jdbc.queryForMap("SELECT id, amount, reason, reference_id FROM reward_grants WHERE user_id = ?",
                seed.user())).containsEntry("id", ResolveAiResultReportUseCase.refundGrantId(seed.report().id()))
                .containsEntry("amount", 3).containsEntry("reason", "AI_GRADING_REFUND")
                .containsEntry("reference_id", seed.ledger().toString());
        assertThat(workItemStatus(seed)).isEqualTo("DONE");
        AiResultReportResolvedV1 event = storedEvent(seed);
        assertThat(event.status()).isEqualTo("ACCEPTED");
        assertThat(event.fault()).isEqualTo("SCORE");
        assertThat(event.refundedPoints()).isEqualTo(3);
        assertThat(event.userId()).isEqualTo(seed.user());
        assertThat(event.subjectId()).isEqualTo(seed.essay().id());
        assertThat(event.resolutionNote()).isEqualTo("Đã xem lại bài");
        assertThat(event.attemptId()).isNull();
    }

    @Test
    void acceptingForTheFeedbackLeavesEvidenceMasteryAndReviewsAloneButStillRefunds() throws Exception {
        Seed seed = seedReportedEssay();

        var view = resolver().execute(UUID.randomUUID(), seed.report().id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.FEEDBACK, "Nhận xét chưa phù hợp");

        assertThat(view.fault()).isEqualTo(AiResultReportFault.FEEDBACK);
        assertThat(evidenceRows(seed)).isEqualTo(2);
        assertThat(reviewStatus(seed)).isEqualTo("PENDING");
        verify(profiles, never()).rebuild(any(), any());
        assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ? AND reason = 'AI_GRADING_REFUND' "
                + "AND amount = 3 AND id = ?", seed.user(), ResolveAiResultReportUseCase.refundGrantId(seed.report().id())))
                .isEqualTo(1);
        assertThat(workItemStatus(seed)).isEqualTo("DONE");
        assertThat(storedEvent(seed).fault()).isEqualTo("FEEDBACK");
        assertThat(storedEvent(seed).refundedPoints()).isEqualTo(3);
    }

    @Test
    void dismissingChangesNothingAboutTheLearnerAndStillTellsThem() throws Exception {
        Seed seed = seedReportedEssay();

        var view = resolver().execute(UUID.randomUUID(), seed.report().id(), AiResultReportDecision.DISMISS, null,
                "Điểm hợp lý");

        assertThat(view.status()).isEqualTo(AiResultReportStatus.DISMISSED);
        var stored = reports.findById(seed.report().id()).orElseThrow();
        assertThat(stored.status()).isEqualTo(AiResultReportStatus.DISMISSED);
        assertThat(stored.resolutionNote()).isEqualTo("Điểm hợp lý");
        assertThat(stored.resolvedAt()).isNotNull();
        assertThat(evidenceRows(seed)).isEqualTo(2);
        assertThat(reviewStatus(seed)).isEqualTo("PENDING");
        assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ?", seed.user())).isZero();
        assertThat(workItemStatus(seed)).isEqualTo("DONE");
        AiResultReportResolvedV1 event = storedEvent(seed);
        assertThat(event.status()).isEqualTo("DISMISSED");
        assertThat(event.fault()).isNull();
        assertThat(event.refundedPoints()).isZero();
        assertThat(event.resolutionNote()).isEqualTo("Điểm hợp lý");
    }

    @Test
    void theEventWaitsInTheOutboxForTheRelayAndASecondDecisionWritesNoSecondEvent() throws Exception {
        Seed seed = seedReportedEssay();
        resolver().execute(UUID.randomUUID(), seed.report().id(), AiResultReportDecision.DISMISS, null, "Điểm hợp lý");

        UUID eventId = ResolveAiResultReportUseCase.resolvedEventId(seed.report().id());
        List<com.ieltspath.commonoutbox.OutboxRecord> due = new com.ieltspath.commonoutbox.JdbcOutboxStore(
                jdbc, "placement_speaking_outbox").claim(500, java.time.Duration.ofSeconds(60)).stream()
                .filter(event -> event.id().equals(eventId)).toList();

        assertThat(due).singleElement().satisfies(event -> {
            assertThat(event.eventType()).isEqualTo("AiResultReportResolved.v1");
            assertThat(JSON.readTree(event.payload()).get("reportId").asText()).isEqualTo(seed.report().id().toString());
        });
        org.junit.jupiter.api.Assertions.assertThrows(AiResultReportException.class, () -> resolver().execute(
                UUID.randomUUID(), seed.report().id(), AiResultReportDecision.ACCEPT, AiResultReportFault.SCORE, "Đổi ý"));
        assertThat(count("SELECT count(*) FROM placement_speaking_outbox WHERE payload ->> 'reportId' = ? "
                + "AND event_type = 'AiResultReportResolved.v1'", seed.report().id().toString())).isEqualTo(1);
        var store = new com.ieltspath.commonoutbox.JdbcOutboxStore(jdbc, "placement_speaking_outbox");
        store.markPublished(due.get(0).id(), Instant.now());
        assertThat(store.claim(500, java.time.Duration.ofSeconds(60))).noneMatch(event -> event.id().equals(eventId));
    }

    @Test
    void anOutboxEventAddedTwiceUnderTheSameIdIsKeptOnce() {
        UUID id = UUID.randomUUID();

        outbox.appendOutbox(id, "AiResultReportResolved.v1", "{\"reportId\":\"x\"}", Instant.now());
        outbox.appendOutbox(id, "AiResultReportResolved.v1", "{\"reportId\":\"y\"}", Instant.now());

        assertThat(count("SELECT count(*) FROM placement_speaking_outbox WHERE id = ?", id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT payload ->> 'reportId' FROM placement_speaking_outbox WHERE id = ?",
                String.class, id)).isEqualTo("x");
    }

    // ---- the limit holds under parallel requests ------------------------------------------------------------------

    @Test
    void twoReportsSentAtOnceCannotBothPassALimitOfOne() throws Exception {
        UUID user = UUID.randomUUID();
        UUID firstEssay = UUID.randomUUID();
        UUID secondEssay = UUID.randomUUID();
        var subjects = mock(AiResultSubjects.class);
        for (UUID id : List.of(firstEssay, secondEssay)) {
            WritingSubmission essay = AiResultReportFixtures.lessonEssay(user, AiResultReportFixtures.prompt(
                    UUID.randomUUID(), List.of()), AiResultReportFixtures.grade(), 0, null).gradedAt(Instant.now());
            when(subjects.find(user, AiResultSubjectType.WRITING_SUBMISSION, id))
                    .thenReturn(Optional.of(new ReportedResult.Writing(essay)));
        }
        var create = new CreateAiResultReportUseCase(new JdbcLearnerLock(jdbc), subjects, reports, staff, outbox, JSON,
                new AiResultReportSettings(1, 30, 72));
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> outcomes = new ArrayList<>();
            for (UUID id : List.of(firstEssay, secondEssay)) {
                outcomes.add(pool.submit(() -> {
                    start.await();
                    try {
                        transactions.execute(status -> create.execute(user, AiResultSubjectType.WRITING_SUBMISSION, id,
                                AiResultReportReason.OFFENSIVE, null));
                        return "CREATED";
                    } catch (AiResultReportException refused) {
                        return refused.getDetails().get("code");
                    }
                }));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> outcome : outcomes) results.add(outcome.get());

            assertThat(results).containsExactlyInAnyOrder("CREATED", "AI_RESULT_REPORT_LIMIT");
            assertThat(count("SELECT count(*) FROM ai_result_reports WHERE user_id = ?", user)).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM work_items WHERE subject_user_id = ? AND kind = 'AI_RESULT_REPORT'",
                    user)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }
}
