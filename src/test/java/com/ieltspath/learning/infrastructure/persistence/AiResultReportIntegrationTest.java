package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.mastery.port.QuestionEventLog.PracticeAnswer;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.staff.service.AiResultEvidenceDrop;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.service.ReportedResult;
import com.ieltspath.learning.domain.gamification.repository.RewardGrantRepository.PendingGrant;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkStatus;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Runs the SQL of AI result reports on PostgreSQL with every Learning migration: the report table, its work item and
 * refund grant, how each kind of result finds and takes back only its own evidence, and the reviews an accepted report
 * cancels or releases.
 */
@Testcontainers(disabledWithoutDocker = true)
class AiResultReportIntegrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    private static JdbcTemplate jdbc;
    private static NamedParameterJdbcTemplate named;
    private static JdbcAiResultReportRepository reports;
    private static JdbcStaffInsightRepository staff;
    private static JdbcRewardGrantRepository grants;
    private static JdbcKnowledgeEvidenceRepository evidence;
    private static JdbcReviewItemRepository reviews;
    private static JdbcAssessmentEssayLookup essays;
    private static JdbcAssessmentResultLog results;
    private static JdbcQuestionEventLog events;
    private static final ObjectMapper JSON = Jackson2ObjectMapperBuilder.json().build();

    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final SpeakingSubmissionRepository speaking = mock(SpeakingSubmissionRepository.class);
    private final WritingSubmissionRepository writing = mock(WritingSubmissionRepository.class);
    private final AiResultEvidenceDrop drop = new AiResultEvidenceDrop(evidence, attempts, speaking, essays,
            new com.ieltspath.learning.application.writing.service.WritingMasteryCounting(
                    new JdbcWritingCountedPromptRepository(jdbc)));

    @BeforeAll
    static void migrate() {
        var source = new PGSimpleDataSource();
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
        results = new JdbcAssessmentResultLog(named);
        events = new JdbcQuestionEventLog(named);
    }

    private static int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    // ---- the report table, its work item and its refund grant ------------------------------------------------------

    private AiResultReport open(UUID user, AiResultSubjectType type, UUID subjectId, AiResultReportReason reason,
                                String note, int cost, UUID ledger) {
        return AiResultReport.open(UUID.randomUUID(), user, type, subjectId, reason, note, cost, ledger,
                Instant.parse("2026-12-02T08:00:00Z"), java.time.Duration.ofHours(72));
    }

    @Test
    void aReportRoundTripsWithTheChargeItKept() {
        UUID user = UUID.randomUUID();
        UUID subject = UUID.randomUUID();
        UUID ledger = UUID.randomUUID();
        AiResultReport report = open(user, AiResultSubjectType.SPEAKING_SUBMISSION, subject,
                AiResultReportReason.OTHER, "Phát âm bị chấm sai", 5, ledger);

        assertThat(reports.insert(report)).isTrue();

        AiResultReport stored = reports.findBySubject(AiResultSubjectType.SPEAKING_SUBMISSION, subject).orElseThrow();
        assertThat(stored.id()).isEqualTo(report.id());
        assertThat(stored.userId()).isEqualTo(user);
        assertThat(stored.reason()).isEqualTo(AiResultReportReason.OTHER);
        assertThat(stored.note()).isEqualTo("Phát âm bị chấm sai");
        assertThat(stored.status()).isEqualTo(AiResultReportStatus.PENDING);
        assertThat(stored.pointCost()).isEqualTo(5);
        assertThat(stored.debitLedgerEntryId()).isEqualTo(ledger);
        assertThat(stored.createdAt()).isEqualTo(Instant.parse("2026-12-02T08:00:00Z"));
        assertThat(reports.findById(report.id())).isPresent();
        assertThat(reports.findForUpdate(report.id())).isPresent();
        assertThat(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subject)).isEmpty();
    }

    @Test
    void aResultCanBeReportedOnlyOnce() {
        UUID subject = UUID.randomUUID();
        AiResultReport first = open(UUID.randomUUID(), AiResultSubjectType.WRITING_SUBMISSION, subject,
                AiResultReportReason.WRONG_SCORE, null, 0, null);
        AiResultReport second = open(first.userId(), AiResultSubjectType.WRITING_SUBMISSION, subject,
                AiResultReportReason.OFFENSIVE, null, 0, null);

        assertThat(reports.insert(first)).isTrue();
        assertThat(reports.insert(second)).isFalse();

        assertThat(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subject).orElseThrow().id())
                .isEqualTo(first.id());
        assertThat(reports.findById(second.id())).isEmpty();
    }

    @Test
    void aDecisionIsStoredOnceWithItsRefund() {
        UUID examiner = UUID.randomUUID();
        AiResultReport report = open(UUID.randomUUID(), AiResultSubjectType.WRITING_SUBMISSION, UUID.randomUUID(),
                AiResultReportReason.WRONG_SCORE, null, 3, UUID.randomUUID());
        reports.insert(report);
        report.accept(examiner, AiResultReportFault.FEEDBACK, "Đã xem lại", Instant.parse("2026-12-02T09:00:00Z"));

        assertThat(reports.saveResolution(report)).isTrue();
        assertThat(reports.saveResolution(report)).isFalse();

        AiResultReport stored = reports.findById(report.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(stored.fault()).isEqualTo(AiResultReportFault.FEEDBACK);
        assertThat(stored.resolutionNote()).isEqualTo("Đã xem lại");
        assertThat(stored.resolvedBy()).isEqualTo(examiner);
        assertThat(stored.resolvedAt()).isEqualTo(Instant.parse("2026-12-02T09:00:00Z"));
        assertThat(stored.refundedPoints()).isEqualTo(3);
    }

    @Test
    void theDatabaseRefusesWhatTheAggregateWouldNotBuild() {
        String insert = "INSERT INTO ai_result_reports (id, user_id, subject_type, subject_id, reason, note, status, "
                + "resolved_by, resolved_at, resolution_note, due_at) VALUES (?, ?, 'WRITING_SUBMISSION', ?, ?, ?, ?, ?, ?, ?, "
                + "now() + interval '72 hours')";
        java.sql.Timestamp at = java.sql.Timestamp.from(Instant.now());

        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "OTHER",
                null, "PENDING", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "BORING",
                null, "PENDING", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "OFFENSIVE",
                "x".repeat(1001), "PENDING", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "OFFENSIVE",
                null, "DISMISSED", null, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "OFFENSIVE", null,
                "DISMISSED", UUID.randomUUID(), at, "Đã xử lý")).isEqualTo(1);
        // An accepted report names its fault; no other report has one.
        String withFault = "INSERT INTO ai_result_reports (id, user_id, subject_type, subject_id, reason, status, fault, "
                + "resolved_by, resolved_at, resolution_note, due_at) VALUES (?, ?, 'WRITING_SUBMISSION', ?, 'OFFENSIVE', ?, ?, ?, ?, "
                + "?, now() + interval '72 hours')";
        assertThatThrownBy(() -> jdbc.update(withFault, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "ACCEPTED", null, UUID.randomUUID(), at, "Đã xử lý")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(withFault, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "DISMISSED", "SCORE", UUID.randomUUID(), at, "Đã xử lý")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(withFault, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "ACCEPTED", "EVERYTHING", UUID.randomUUID(), at, "Đã xử lý")).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(withFault, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "ACCEPTED", "SCORE",
                UUID.randomUUID(), at, "Đã xử lý")).isEqualTo(1);
    }

    @Test
    void theDeadlineIsStoredWithTheReportAndMustFollowItsCreation() {
        AiResultReport report = open(UUID.randomUUID(), AiResultSubjectType.WRITING_SUBMISSION, UUID.randomUUID(),
                AiResultReportReason.WRONG_SCORE, null, 3, UUID.randomUUID());
        assertThat(reports.insert(report)).isTrue();

        assertThat(reports.findById(report.id()).orElseThrow().dueAt())
                .isEqualTo(Instant.parse("2026-12-02T08:00:00Z").plus(java.time.Duration.ofHours(72)));

        String insert = "INSERT INTO ai_result_reports (id, user_id, subject_type, subject_id, reason, created_at, due_at) "
                + "VALUES (?, ?, 'WRITING_SUBMISSION', ?, 'OFFENSIVE', ?, ?)";
        java.sql.Timestamp at = java.sql.Timestamp.from(Instant.parse("2026-12-02T08:00:00Z"));
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), at, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), at, at))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theReportWorkItemIsAcceptedByTheQueueAndCompletedOnceDecided() {
        UUID learner = UUID.randomUUID();
        UUID reportId = UUID.randomUUID();
        UUID examiner = UUID.randomUUID();

        assertThat(staff.addWorkItem(Queue.EXAMINER, WorkKind.AI_RESULT_REPORT, learner, reportId,
                "{\"subjectType\":\"WRITING_SUBMISSION\",\"reason\":\"WRONG_SCORE\"}")).isTrue();
        assertThat(staff.addWorkItem(Queue.EXAMINER, WorkKind.AI_RESULT_REPORT, learner, reportId, "{}")).isFalse();
        assertThat(staff.workItems(Set.of(Queue.EXAMINER), WorkStatus.OPEN, WorkKind.AI_RESULT_REPORT))
                .anyMatch(item -> item.subjectRef().equals(reportId) && item.subjectUserId().equals(learner));

        assertThat(staff.completeWorkItem(WorkKind.AI_RESULT_REPORT, reportId, examiner, "ACCEPT")).isTrue();

        var done = jdbc.queryForMap("SELECT status, assignee_id, result FROM work_items WHERE subject_ref = ?", reportId);
        assertThat(done).containsEntry("status", "DONE").containsEntry("assignee_id", examiner)
                .containsEntry("result", "ACCEPT");
        assertThat(staff.completeWorkItem(WorkKind.AI_RESULT_REPORT, UUID.randomUUID(), examiner, "ACCEPT")).isFalse();
    }

    @Test
    void aWorkItemAlreadyTakenKeepsItsAssigneeWhenItIsCompleted() {
        UUID reportId = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        staff.addWorkItem(Queue.EXAMINER, WorkKind.AI_RESULT_REPORT, UUID.randomUUID(), reportId, "{}");
        jdbc.update("UPDATE work_items SET assignee_id = ?, status = 'IN_PROGRESS' WHERE subject_ref = ?", first, reportId);

        staff.completeWorkItem(WorkKind.AI_RESULT_REPORT, reportId, UUID.randomUUID(), "DISMISS");

        assertThat(jdbc.queryForObject("SELECT assignee_id FROM work_items WHERE subject_ref = ?", UUID.class, reportId))
                .isEqualTo(first);
    }

    @Test
    void theRefundGrantIsQueuedOnceUnderItsOwnIdAndSettlesLikeAnyGrant() {
        UUID learner = UUID.randomUUID();
        UUID grantId = UUID.randomUUID();
        UUID ledger = UUID.randomUUID();

        grants.enqueue(grantId, learner, "AI_GRADING_REFUND", ledger.toString(), 3);
        grants.enqueue(grantId, learner, "AI_GRADING_REFUND", ledger.toString(), 3);
        // The same debit refunded under another grant id is still one refund.
        grants.enqueue(UUID.randomUUID(), learner, "AI_GRADING_REFUND", ledger.toString(), 3);

        assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ?", learner)).isEqualTo(1);
        List<PendingGrant> due = grants.claimDue(100, Instant.now()).stream()
                .filter(grant -> grant.userId().equals(learner)).toList();
        assertThat(due).singleElement().satisfies(grant -> {
            assertThat(grant.id()).isEqualTo(grantId);
            assertThat(grant.reason()).isEqualTo("AI_GRADING_REFUND");
            assertThat(grant.referenceId()).isEqualTo(ledger.toString());
            assertThat(grant.amount()).isEqualTo(3);
        });
        assertThat(grants.settle(grantId, "GRANTED", null, Instant.now())).isTrue();
        assertThat(grants.settle(grantId, "FAILED", "X", Instant.now())).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM reward_grants WHERE id = ?", String.class, grantId))
                .isEqualTo("GRANTED");
    }

    @Test
    void aRefundThatAccessRefusesIsKeptAsFailedWithoutBlockingOtherGrants() {
        UUID learner = UUID.randomUUID();
        UUID grantId = UUID.randomUUID();
        grants.enqueue(grantId, learner, "AI_GRADING_REFUND", UUID.randomUUID().toString(), 3);
        grants.enqueue(learner, "BADGE", "first-badge", 10);

        assertThat(grants.settle(grantId, "FAILED", "INVALID_PAYLOAD", Instant.now())).isTrue();

        assertThat(jdbc.queryForObject("SELECT status FROM reward_grants WHERE id = ?", String.class, grantId))
                .isEqualTo("FAILED");
        assertThat(count("SELECT count(*) FROM reward_grants WHERE user_id = ? AND status = 'PENDING'", learner))
                .isEqualTo(1);
    }

    @Test
    void theResultIdOfTheLatestAppliedVersionIsKept() {
        UUID user = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        results.recordVersion(user, attempt, 1, first);
        results.recordVersion(user, attempt, 1, UUID.randomUUID());
        assertThat(jdbc.queryForObject("SELECT result_id FROM assessment_result_versions WHERE attempt_id = ?",
                UUID.class, attempt)).isEqualTo(first);

        results.recordVersion(user, attempt, 2, second);
        assertThat(jdbc.queryForObject("SELECT result_id FROM assessment_result_versions WHERE attempt_id = ?",
                UUID.class, attempt)).isEqualTo(second);
        assertThat(results.appliedVersion(user, attempt)).contains(2);
    }

    // ---- evidence: each kind of result takes back only its own rows ------------------------------------------------

    private void evidenceRow(UUID user, UUID kp, EvidenceSource source, UUID reference, UUID question) {
        KnowledgeEvidence row = KnowledgeEvidence.of(kp, false, source, reference);
        evidence.append(user, List.of(question == null ? row : row.forQuestion(question)));
    }

    private boolean stored(UUID user, UUID reference) {
        return count("SELECT count(*) FROM kp_evidence WHERE user_id = ? AND source_reference_id = ?", user, reference) == 1;
    }

    @Test
    void aLessonEssayLosesItsOwnRowsAndNoOtherEssaysRowForTheSamePoints() {
        UUID user = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID taskPoint = UUID.randomUUID();
        UUID criterionPoint = UUID.randomUUID();
        WritingSubmission essay = AiResultReportFixtures.lessonEssay(user,
                AiResultReportFixtures.prompt(question, List.of(taskPoint)),
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());
        UUID otherEssay = UUID.randomUUID();
        UUID ownTask = LessonEvidenceReference.forWriting(essay.id(), taskPoint);
        UUID ownCriterion = LessonEvidenceReference.forWriting(essay.id(), criterionPoint);
        UUID otherEssayRow = LessonEvidenceReference.forWriting(otherEssay, taskPoint);
        UUID practiceRow = LessonEvidenceReference.forPracticeSet(UUID.randomUUID(), question, taskPoint);
        evidenceRow(user, taskPoint, EvidenceSource.LESSON_WRITING, ownTask, null);
        evidenceRow(user, criterionPoint, EvidenceSource.LESSON_WRITING, ownCriterion, null);
        evidenceRow(user, taskPoint, EvidenceSource.LESSON_WRITING, otherEssayRow, null);
        evidenceRow(user, taskPoint, EvidenceSource.PRACTICE_SET, practiceRow, question);

        Set<UUID> lost = drop.drop(user, new ReportedResult.Writing(essay));

        assertThat(lost).containsExactlyInAnyOrder(taskPoint, criterionPoint);
        assertThat(stored(user, ownTask)).isFalse();
        assertThat(stored(user, ownCriterion)).isFalse();
        assertThat(stored(user, otherEssayRow)).isTrue();
        assertThat(stored(user, practiceRow)).isTrue();
    }

    @Test
    void aPracticeEssayLosesOnlyThePracticeAndTrapRowsOfItsQuestionInThatAttempt() {
        UUID user = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        UUID submitRequest = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID otherQuestion = UUID.randomUUID();
        UUID point = UUID.randomUUID();
        UUID trap = UUID.randomUUID();
        PracticeAttempt attempt = mock(PracticeAttempt.class);
        when(attempt.requestId()).thenReturn(submitRequest);
        when(attempts.findOwned(user, attemptId)).thenReturn(Optional.of(attempt));
        WritingSubmission essay = AiResultReportFixtures.practiceEssay(user, attemptId,
                AiResultReportFixtures.prompt(question, List.of(point)), AiResultReportFixtures.grade(),
                3, UUID.randomUUID());
        UUID ownPractice = LessonEvidenceReference.forPracticeSet(submitRequest, question, point);
        UUID ownTrap = LessonEvidenceReference.forPracticeSet(submitRequest, question, trap);
        UUID otherQuestionRow = LessonEvidenceReference.forPracticeSet(submitRequest, otherQuestion, point);
        UUID otherAttemptRow = LessonEvidenceReference.forPracticeSet(UUID.randomUUID(), question, point);
        UUID lessonWriting = LessonEvidenceReference.forWriting(essay.id(), point);
        evidenceRow(user, point, EvidenceSource.PRACTICE_SET, ownPractice, question);
        evidenceRow(user, trap, EvidenceSource.ERROR_TRAP, ownTrap, question);
        evidenceRow(user, point, EvidenceSource.PRACTICE_SET, otherQuestionRow, otherQuestion);
        evidenceRow(user, point, EvidenceSource.PRACTICE_SET, otherAttemptRow, question);
        evidenceRow(user, point, EvidenceSource.LESSON_WRITING, lessonWriting, null);

        Set<UUID> lost = drop.drop(user, new ReportedResult.Writing(essay));

        assertThat(lost).containsExactlyInAnyOrder(point, trap);
        assertThat(stored(user, ownPractice)).isFalse();
        assertThat(stored(user, ownTrap)).isFalse();
        assertThat(stored(user, otherQuestionRow)).isTrue();
        assertThat(stored(user, otherAttemptRow)).isTrue();
        assertThat(stored(user, lessonWriting)).isTrue();
    }

    @Test
    void aPracticeSpeakingSubmissionLosesTheSpeakingAndTrapRowsOfItsQuestions() {
        UUID user = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        UUID submitRequest = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID point = UUID.randomUUID();
        PracticeAttempt attempt = mock(PracticeAttempt.class);
        when(attempt.requestId()).thenReturn(submitRequest);
        when(attempts.findOwned(user, attemptId)).thenReturn(Optional.of(attempt));
        SpeakingSubmission submission = AiResultReportFixtures.speaking(user, attemptId, SpeakingSubmissionStatus.GRADED,
                5, UUID.randomUUID(), question);
        when(speaking.findLatestForAttempt(user, attemptId)).thenReturn(Optional.of(submission));
        UUID spoken = LessonEvidenceReference.forPracticeSet(submitRequest, question, point);
        UUID objective = LessonEvidenceReference.forPracticeSet(submitRequest, UUID.randomUUID(), point);
        evidenceRow(user, point, EvidenceSource.LESSON_SPEAKING, spoken, question);
        evidenceRow(user, point, EvidenceSource.PRACTICE_SET, objective, UUID.randomUUID());

        Set<UUID> lost = drop.drop(user, new ReportedResult.Speaking(submission));

        assertThat(lost).containsExactly(point);
        assertThat(stored(user, spoken)).isFalse();
        assertThat(stored(user, objective)).isTrue();
    }

    private record AssessmentSeed(UUID user, UUID attemptId, UUID resultId, UUID attemptItemId, UUID essayQuestion,
                                  UUID essayItemResult, UUID objectiveItemResult, UUID sharedPoint, UUID essayPoint) {}

    /** An attempt of a topic test with an essay and an objective item that share a knowledge point. */
    private AssessmentSeed seedAssessment(String jobStatus, boolean graded) throws Exception {
        UUID user = UUID.randomUUID();
        var seed = new AssessmentSeed(user, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        UUID objectiveQuestion = UUID.randomUUID();
        events.append(List.of(
                new QuestionAttemptEvent(user, seed.essayQuestion(), List.of(seed.sharedPoint(), seed.essayPoint()),
                        false, null, null, null, null, QuestionEventSource.ASSESSMENT, seed.essayItemResult(),
                        seed.attemptId(), true, null),
                new QuestionAttemptEvent(user, objectiveQuestion, List.of(seed.sharedPoint()), true, null, null, null,
                        null, QuestionEventSource.ASSESSMENT, seed.objectiveItemResult(), seed.attemptId(), true, null)));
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
        TestEssayGrade grade = graded
                ? new TestEssayGrade(seed.attemptItemId(), "TASK_2", 120, false, "My topic test essay",
                        AiResultReportFixtures.grade(seed.essayPoint()), null)
                : new TestEssayGrade(seed.attemptItemId(), "TASK_2", 120, null, "My topic test essay", null, "NOT_CONFIGURED");
        jdbc.update("INSERT INTO essay_grading_jobs (event_id, attempt_id, user_id, payload, status, result) "
                        + "VALUES (?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb))", request.eventId(), seed.attemptId(), user,
                JSON.writeValueAsString(request), jobStatus, JSON.writeValueAsString(List.of(grade)));
        return seed;
    }

    private AiResultSubjects subjects() {
        return new AiResultSubjects(writing, speaking, essays, new JdbcPlacementSpeakingJobStore(jdbc), JSON);
    }

    @Test
    void anAssessmentEssayLosesTheRowsOfItsOwnItemAndNotTheOtherItemsOnTheSamePoint() throws Exception {
        AssessmentSeed seed = seedAssessment("GRADED", true);

        ReportedResult found = subjects().find(seed.user(), AiResultSubjectType.ASSESSMENT_ESSAY, seed.attemptItemId())
                .orElseThrow();
        assertThat(found.reportable()).isTrue();
        assertThat(found.pointCost()).isZero();
        assertThat(found.display().text()).isEqualTo("My topic test essay");
        assertThat(found.display().question()).isEqualTo("Some people think...");
        assertThat(found.display().overallBand()).isEqualByComparingTo("5.0");

        Set<UUID> lost = drop.drop(seed.user(), found);

        assertThat(lost).containsExactlyInAnyOrder(seed.sharedPoint(), seed.essayPoint());
        assertThat(stored(seed.user(), LessonEvidenceReference.forAssessment(seed.resultId(), 1,
                seed.essayItemResult(), seed.sharedPoint()))).isFalse();
        assertThat(stored(seed.user(), LessonEvidenceReference.forAssessment(seed.resultId(), 1,
                seed.essayItemResult(), seed.essayPoint()))).isFalse();
        assertThat(stored(seed.user(), LessonEvidenceReference.forAssessment(seed.resultId(), 1,
                seed.objectiveItemResult(), seed.sharedPoint()))).isTrue();
    }

    @Test
    void anAssessmentResultAppliedWithoutAResultIdKeepsItsEvidence() throws Exception {
        AssessmentSeed seed = seedAssessment("GRADED", true);
        jdbc.update("UPDATE assessment_result_versions SET result_id = NULL WHERE attempt_id = ?", seed.attemptId());
        ReportedResult found = subjects().find(seed.user(), AiResultSubjectType.ASSESSMENT_ESSAY, seed.attemptItemId())
                .orElseThrow();

        assertThat(drop.drop(seed.user(), found)).isEmpty();

        assertThat(count("SELECT count(*) FROM kp_evidence WHERE user_id = ?", seed.user())).isEqualTo(3);
    }

    @Test
    void anAssessmentEssayIsFoundOnlyForItsLearnerAndOnlyReportableOnceGraded() throws Exception {
        AssessmentSeed graded = seedAssessment("GRADED", true);
        AssessmentSeed failed = seedAssessment("FAILED", false);

        assertThat(subjects().find(UUID.randomUUID(), AiResultSubjectType.ASSESSMENT_ESSAY, graded.attemptItemId()))
                .isEmpty();
        assertThat(subjects().find(graded.user(), AiResultSubjectType.ASSESSMENT_ESSAY, UUID.randomUUID())).isEmpty();
        ReportedResult withoutGrade = subjects().find(failed.user(), AiResultSubjectType.ASSESSMENT_ESSAY,
                failed.attemptItemId()).orElseThrow();
        assertThat(withoutGrade.reportable()).isFalse();
        assertThat(withoutGrade.display().result()).isNull();
    }

    @Test
    void anEssayWaitingForItsJobIsFoundButNotReportable() throws Exception {
        AssessmentSeed seed = seedAssessment("PROCESSING", true);
        jdbc.update("UPDATE essay_grading_jobs SET result = NULL WHERE attempt_id = ?", seed.attemptId());

        ReportedResult waiting = subjects().find(seed.user(), AiResultSubjectType.ASSESSMENT_ESSAY, seed.attemptItemId())
                .orElseThrow();

        assertThat(waiting.reportable()).isFalse();
    }

    // ---- placement Speaking ----------------------------------------------------------------------------------------

    private UUID placementSpeakingJob(UUID user, String status, String resultJson) throws Exception {
        UUID attemptId = UUID.randomUUID();
        String payload = JSON.writeValueAsString(java.util.Map.of("data", java.util.Map.of("items", List.of(
                java.util.Map.of("part_no", 1, "question_no", 1, "question", "Describe your hometown.")))));
        jdbc.update("INSERT INTO placement_speaking_jobs (event_id, attempt_id, user_id, payload, status, result, completed_at) "
                        + "VALUES (?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb), ?)",
                UUID.randomUUID(), attemptId, user, payload, status, resultJson,
                resultJson == null ? null : java.sql.Timestamp.from(java.time.Instant.now()));
        return attemptId;
    }

    @Test
    void thePlacementSpeakingOfALearnerIsReportableOnceGraded() throws Exception {
        UUID user = UUID.randomUUID();
        UUID attempt = placementSpeakingJob(user, "GRADED",
                "{\"overallBand\":6.0,\"criteria\":[],\"transcripts\":[{\"partNo\":1,\"questionNo\":1,"
                        + "\"question\":\"Describe your hometown.\",\"transcript\":\"I live in a small town.\"}]}");

        ReportedResult found = subjects().find(user, AiResultSubjectType.PLACEMENT_SPEAKING, attempt).orElseThrow();

        assertThat(found.reportable()).isTrue();
        assertThat(found.pointCost()).isZero();
        assertThat(found.debitLedgerEntryId()).isNull();
        assertThat(found.attemptId()).isEqualTo(attempt);
        assertThat(found.gradedAt()).isNotNull();
        assertThat(found.display().overallBand()).isEqualByComparingTo("6.0");
        assertThat(found.display().text()).contains("Describe your hometown.").contains("I live in a small town.");
    }

    @Test
    void thePlacementSpeakingIsFoundOnlyForItsLearnerAndNotReportableUntilGraded() throws Exception {
        UUID user = UUID.randomUUID();
        UUID graded = placementSpeakingJob(user, "GRADED", "{\"overallBand\":5.5}");
        UUID failed = placementSpeakingJob(user, "FAILED", null);
        UUID waiting = placementSpeakingJob(user, "PENDING", null);

        assertThat(subjects().find(UUID.randomUUID(), AiResultSubjectType.PLACEMENT_SPEAKING, graded)).isEmpty();
        assertThat(subjects().find(user, AiResultSubjectType.PLACEMENT_SPEAKING, UUID.randomUUID())).isEmpty();
        assertThat(subjects().find(user, AiResultSubjectType.PLACEMENT_SPEAKING, failed).orElseThrow().reportable())
                .isFalse();
        assertThat(subjects().find(user, AiResultSubjectType.PLACEMENT_SPEAKING, waiting).orElseThrow().reportable())
                .isFalse();
    }

    @Test
    void thePlacementSpeakingWritesNoEvidenceSoNothingIsDropped() throws Exception {
        UUID user = UUID.randomUUID();
        UUID attempt = placementSpeakingJob(user, "GRADED", "{\"overallBand\":5.0}");
        ReportedResult found = subjects().find(user, AiResultSubjectType.PLACEMENT_SPEAKING, attempt).orElseThrow();

        assertThat(drop.drop(user, found)).isEmpty();
    }

    @Test
    void aReportOfThePlacementSpeakingIsStoredOncePerAttempt() {
        UUID user = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        String insert = "INSERT INTO ai_result_reports (id, user_id, subject_type, subject_id, reason, point_cost, due_at) "
                + "VALUES (?, ?, 'PLACEMENT_SPEAKING', ?, 'WRONG_SCORE', 0, CURRENT_TIMESTAMP + INTERVAL '72 hours')";
        jdbc.update(insert, UUID.randomUUID(), user, attempt);

        org.junit.jupiter.api.Assertions.assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update(insert, UUID.randomUUID(), user, attempt));
    }

    // ---- reviews ---------------------------------------------------------------------------------------------------

    private UUID attemptRow(UUID user) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO practice_attempts (id, user_id, lesson_id, skill, package_id, package_version_id) "
                + "VALUES (?, ?, ?, 'WRITING', ?, ?)", id, user, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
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

    @Test
    void anAcceptedGradingCancelsOnlyTheOptionalPendingCriterionReviewsItRaised() {
        UUID user = UUID.randomUUID();
        UUID essay = UUID.randomUUID();
        UUID otherEssay = UUID.randomUUID();
        UUID writingReview = review(user, UUID.randomUUID(), "WRITING_CRITERION", false, "PENDING", essay, null);
        UUID speakingReview = review(user, UUID.randomUUID(), "SPEAKING_CRITERION", false, "PENDING", essay, null);
        UUID blockingReview = review(user, UUID.randomUUID(), "WRITING_CRITERION", true, "PENDING", essay, null);
        UUID doneReview = review(user, UUID.randomUUID(), "WRITING_CRITERION", false, "DONE", essay, null);
        UUID skippedReview = review(user, UUID.randomUUID(), "WRITING_CRITERION", false, "SKIPPED", essay, null);
        UUID otherEssayReview = review(user, UUID.randomUUID(), "WRITING_CRITERION", false, "PENDING", otherEssay, null);
        UUID errorPattern = review(user, UUID.randomUUID(), "ERROR_PATTERN", false, "PENDING", null, null);

        int cancelled = reviews.cancelOptionalCriterionReviewsFrom(user, essay);

        assertThat(cancelled).isEqualTo(2);
        assertThat(statusOf(writingReview)).isEqualTo("CANCELLED");
        assertThat(statusOf(speakingReview)).isEqualTo("CANCELLED");
        assertThat(statusOf(blockingReview)).isEqualTo("PENDING");
        assertThat(statusOf(doneReview)).isEqualTo("DONE");
        assertThat(statusOf(skippedReview)).isEqualTo("SKIPPED");
        assertThat(statusOf(otherEssayReview)).isEqualTo("PENDING");
        assertThat(statusOf(errorPattern)).isEqualTo("PENDING");
        assertThat(reviews.cancelOptionalCriterionReviewsFrom(user, essay)).isZero();
        assertThat(reviews.cancelOptionalCriterionReviewsFrom(UUID.randomUUID(), essay)).isZero();
    }

    @Test
    void aCancelledReviewIsNeitherPendingNorFinishedAndIsListedUnderItsOwnStatus() {
        UUID user = UUID.randomUUID();
        UUID essay = UUID.randomUUID();
        UUID kp = UUID.randomUUID();
        UUID cancelled = review(user, kp, "WRITING_CRITERION", false, "PENDING", essay, null);
        UUID stillPending = review(user, UUID.randomUUID(), "WRITING_CRITERION", false, "PENDING", UUID.randomUUID(), null);
        UUID done = review(user, UUID.randomUUID(), "PRACTICE", false, "DONE", null, null);
        UUID lesson = jdbc.queryForObject("SELECT lesson_id FROM review_items WHERE id = ?", UUID.class, cancelled);
        reviews.cancelOptionalCriterionReviewsFrom(user, essay);

        assertThat(reviews.findPending(user)).extracting(pending -> pending.reviewId()).containsExactly(stillPending);
        assertThat(reviews.list(user, ReviewStatus.PENDING, null, 10)).extracting(entry -> entry.reviewId())
                .containsExactly(stillPending);
        assertThat(reviews.list(user, ReviewStatus.CANCELLED, null, 10)).extracting(entry -> entry.reviewId())
                .containsExactly(cancelled);
        assertThat(reviews.list(user, ReviewStatus.DONE, null, 10)).extracting(entry -> entry.reviewId())
                .containsExactly(done);
        assertThat(reviews.list(user, ReviewStatus.SKIPPED, null, 10)).isEmpty();
        assertThat(reviews.findForTopic(user, List.of(lesson)).pending()).extracting(pending -> pending.reviewId())
                .containsExactly(stillPending);
        assertThat(reviews.findBlockingByPoint(user, List.of(kp))).isEmpty();
        assertThat(jdbc.queryForObject("SELECT done_at IS NOT NULL FROM review_items WHERE id = ?", Boolean.class,
                cancelled)).isTrue();
        // The point can hold a new pending review again.
        UUID again = review(user, kp, "WRITING_CRITERION", false, "PENDING", UUID.randomUUID(), null);
        assertThat(statusOf(again)).isEqualTo("PENDING");
    }

    @Test
    void aTrapReviewMadeFromAPracticeAttemptStoresTheAttemptAndOneMadeElsewhereDoesNot() {
        UUID user = UUID.randomUUID();
        UUID attempt = attemptRow(user);
        UUID fromAttempt = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        UUID lesson = UUID.randomUUID();

        reviews.insertPending(user, List.of(new com.ieltspath.learning.domain.review.service.ReviewRule.ReviewCandidate(fromAttempt,
                lesson, null)), false, "ERROR_PATTERN", attempt);
        reviews.insertPending(user, List.of(new com.ieltspath.learning.domain.review.service.ReviewRule.ReviewCandidate(elsewhere,
                lesson, null)), false, "ERROR_PATTERN");

        assertThat(jdbc.queryForObject("SELECT source_attempt_id FROM review_items WHERE user_id = ? AND knowledge_point_id = ?",
                UUID.class, user, fromAttempt)).isEqualTo(attempt);
        assertThat(jdbc.queryForObject("SELECT source_attempt_id FROM review_items WHERE user_id = ? AND knowledge_point_id = ?",
                UUID.class, user, elsewhere)).isNull();
        assertThat(reviews.cancelOptionalErrorPatternReviewsFrom(user, attempt, List.of(fromAttempt, elsewhere))).isEqualTo(1);
        assertThat(reviews.cancelOptionalErrorPatternReviewsFrom(user, attempt, List.of())).isZero();
        assertThat(statusOf(jdbc.queryForObject("SELECT id FROM review_items WHERE user_id = ? AND knowledge_point_id = ?",
                UUID.class, user, fromAttempt))).isEqualTo("CANCELLED");
        assertThat(statusOf(jdbc.queryForObject("SELECT id FROM review_items WHERE user_id = ? AND knowledge_point_id = ?",
                UUID.class, user, elsewhere))).isEqualTo("PENDING");
    }

    @Test
    void anAcceptedPracticeEssayReleasesTheBlockingReviewsOfItsPointsFromThatAttemptOnly() {
        UUID user = UUID.randomUUID();
        UUID attempt = attemptRow(user);
        UUID otherAttempt = attemptRow(user);
        UUID released = review(user, UUID.randomUUID(), "PRACTICE", true, "PENDING", null, attempt);
        UUID releasedPoint = jdbc.queryForObject("SELECT knowledge_point_id FROM review_items WHERE id = ?", UUID.class,
                released);
        UUID otherPointReview = review(user, UUID.randomUUID(), "PRACTICE", true, "PENDING", null, attempt);
        UUID otherAttemptReview = review(user, UUID.randomUUID(), "PRACTICE", true, "PENDING", null, otherAttempt);
        UUID otherAttemptPoint = jdbc.queryForObject("SELECT knowledge_point_id FROM review_items WHERE id = ?",
                UUID.class, otherAttemptReview);
        UUID optional = review(user, UUID.randomUUID(), "PRACTICE", false, "PENDING", null, attempt);
        UUID optionalPoint = jdbc.queryForObject("SELECT knowledge_point_id FROM review_items WHERE id = ?", UUID.class,
                optional);
        UUID finished = review(user, UUID.randomUUID(), "PRACTICE", true, "DONE", null, attempt);
        UUID finishedPoint = jdbc.queryForObject("SELECT knowledge_point_id FROM review_items WHERE id = ?", UUID.class,
                finished);
        UUID waiting = review(user, UUID.randomUUID(), "DIAGNOSTIC", true, "PENDING", null, null);
        jdbc.update("UPDATE review_items SET waiting_on_review_ids = ARRAY[CAST(? AS uuid), CAST(? AS uuid)] WHERE id = ?",
                released, otherPointReview, waiting);

        List<UUID> result = reviews.releaseBlockingPracticeReviews(user, attempt,
                List.of(releasedPoint, otherAttemptPoint, optionalPoint, finishedPoint));

        assertThat(result).containsExactly(released);
        var row = jdbc.queryForMap("SELECT status, blocking, stage, theory_reason, unblocked_at FROM review_items "
                + "WHERE id = ?", released);
        assertThat(row).containsEntry("status", "PENDING").containsEntry("blocking", false)
                .containsEntry("stage", "PRACTICE").containsEntry("theory_reason", null);
        assertThat(row.get("unblocked_at")).isNotNull();
        // It stays in the basket as an unblocked review, which Practice no longer waits for.
        assertThat(reviews.findPending(user)).filteredOn(pending -> pending.reviewId().equals(released))
                .singleElement().satisfies(pending -> {
                    assertThat(pending.blocking()).isFalse();
                    assertThat(pending.unblocked()).isTrue();
                });
        assertThat(jdbc.queryForObject("SELECT blocking FROM review_items WHERE id = ?", Boolean.class, otherPointReview))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT blocking FROM review_items WHERE id = ?", Boolean.class,
                otherAttemptReview)).isTrue();
        assertThat(jdbc.queryForObject("SELECT blocking FROM review_items WHERE id = ?", Boolean.class, optional))
                .isFalse();
        assertThat(jdbc.queryForObject("SELECT unblocked_at IS NULL FROM review_items WHERE id = ?", Boolean.class,
                optional)).isTrue();
        assertThat(statusOf(finished)).isEqualTo("DONE");
        // A review that waited for the released one waits only for the other.
        assertThat(jdbc.queryForObject("SELECT array_to_string(waiting_on_review_ids, ',') FROM review_items WHERE id = ?",
                String.class, waiting)).isEqualTo(otherPointReview.toString());
        assertThat(reviews.releaseBlockingPracticeReviews(user, attempt, List.of(releasedPoint))).isEmpty();
        assertThat(reviews.releaseBlockingPracticeReviews(user, attempt, List.of())).isEmpty();
    }

    @Test
    void thePracticeAnswersOfASubmitRequestAreReadWithTheirPointsAndVerdicts() {
        UUID user = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID unjudged = UUID.randomUUID();
        UUID point = UUID.randomUUID();
        UUID otherPoint = UUID.randomUUID();
        events.append(List.of(
                QuestionAttemptEvent.of(user, first, List.of(point, otherPoint), false, null, null,
                        QuestionEventSource.PRACTICE_SET, request, true),
                QuestionAttemptEvent.of(user, second, List.of(point), true, null, null,
                        QuestionEventSource.PRACTICE_SET, request, true),
                QuestionAttemptEvent.of(user, unjudged, List.of(), null, null, null,
                        QuestionEventSource.PRACTICE_SET, request, true),
                QuestionAttemptEvent.of(user, UUID.randomUUID(), List.of(point), false, null, null,
                        QuestionEventSource.PRACTICE_SET, UUID.randomUUID(), true),
                QuestionAttemptEvent.of(user, UUID.randomUUID(), List.of(point), false, null, null,
                        QuestionEventSource.REVIEW_SET, request, true)));

        List<PracticeAnswer> answers = events.practiceAnswersOf(user, request);

        assertThat(answers).hasSize(3);
        assertThat(answers).filteredOn(answer -> answer.questionVersionId().equals(first)).singleElement()
                .satisfies(answer -> {
                    assertThat(answer.correct()).isFalse();
                    assertThat(answer.knowledgePointIds()).containsExactlyInAnyOrder(point, otherPoint);
                });
        assertThat(answers).filteredOn(answer -> answer.questionVersionId().equals(second)).singleElement()
                .satisfies(answer -> assertThat(answer.correct()).isTrue());
        assertThat(answers).filteredOn(answer -> answer.questionVersionId().equals(unjudged)).singleElement()
                .satisfies(answer -> {
                    assertThat(answer.correct()).isNull();
                    assertThat(answer.knowledgePointIds()).isEmpty();
                });
        assertThat(events.practiceAnswersOf(UUID.randomUUID(), request)).isEmpty();
    }
}
