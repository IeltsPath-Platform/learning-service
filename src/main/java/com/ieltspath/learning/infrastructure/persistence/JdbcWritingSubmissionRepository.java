package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import com.ieltspath.learning.domain.writing.vo.WritingProgressEssay;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.*;
import java.util.HashMap;

@Repository
public class JdbcWritingSubmissionRepository implements WritingSubmissionRepository {
    private static final String COLUMNS = """
            id, user_id, lesson_id, block_id, practice_attempt_id, request_id, essay_text, word_count,
            prompt_snapshot::text AS prompt,
            status, point_cost, debit_ledger_entry_id, failure_code, result::text AS result, overall_band, passed,
            grading_started_at, graded_at, prompt_version, previous_submission_id, revision_no, grading_request_id""";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcWritingSubmissionRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<WritingSubmission> findByRequestId(UUID requestId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE request_id = ?",
                this::submission, requestId).stream().findFirst();
    }

    @Override
    public Optional<WritingSubmission> findForUpdate(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE id = ? FOR UPDATE",
                this::submission, id).stream().findFirst();
    }

    @Override
    public Optional<WritingSubmission> findOwned(UUID id, UUID userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE id = ? AND user_id = ?",
                this::submission, id, userId).stream().findFirst();
    }

    @Override
    public List<WritingSubmission> findGrading(UUID userId, UUID blockId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions "
                + "WHERE user_id = ? AND block_id = ? AND status = 'GRADING'", this::submission, userId, blockId);
    }

    @Override
    public Optional<WritingSubmission> findPaymentPending(UUID userId, UUID blockId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions "
                + "WHERE user_id = ? AND block_id = ? AND status = 'PAYMENT_PENDING' ORDER BY submitted_at DESC, id LIMIT 1",
                this::submission, userId, blockId).stream().findFirst();
    }

    @Override
    public Optional<WritingSubmission> findPaymentPendingForPractice(UUID userId, UUID practiceAttemptId,
                                                                     UUID questionVersionId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE user_id = ? "
                        + "AND practice_attempt_id = ? AND question_version_id = ? AND status = 'PAYMENT_PENDING' "
                        + "ORDER BY submitted_at DESC, id LIMIT 1",
                this::submission, userId, practiceAttemptId, questionVersionId).stream().findFirst();
    }

    @Override
    public Optional<WritingSubmission> findPaymentPendingFree(UUID userId, UUID questionVersionId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE user_id = ? "
                        + "AND source = 'FREE_WRITING' AND question_version_id = ? AND status = 'PAYMENT_PENDING' "
                        + "ORDER BY submitted_at DESC, id LIMIT 1",
                this::submission, userId, questionVersionId).stream().findFirst();
    }

    @Override
    public List<WritingSubmission> findGradingForPractice(UUID userId, UUID practiceAttemptId, UUID questionVersionId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE user_id = ? "
                        + "AND practice_attempt_id = ? AND question_version_id = ? AND status = 'GRADING'",
                this::submission, userId, practiceAttemptId, questionVersionId);
    }

    @Override
    public List<WritingSubmission> findGradingFree(UUID userId, UUID questionVersionId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE user_id = ? "
                        + "AND source = 'FREE_WRITING' AND question_version_id = ? AND status = 'GRADING'",
                this::submission, userId, questionVersionId);
    }

    @Override
    public Optional<WritingSubmission> findLatestSentToExaminer(UUID userId, UUID questionVersionId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions s WHERE user_id = ? "
                        + "AND source = 'FREE_WRITING' AND question_version_id = ? AND status = 'AWAITING_EXAMINER' "
                        + "AND EXISTS (SELECT 1 FROM human_review_requests r WHERE r.submission_id = s.id) "
                        + "ORDER BY submitted_at DESC, id LIMIT 1",
                this::submission, userId, questionVersionId).stream().findFirst();
    }

    @Override
    public Map<UUID, WritingSubmission> latestForPractice(UUID userId, UUID practiceAttemptId) {
        Map<UUID, WritingSubmission> latest = new HashMap<>();
        jdbc.query("SELECT DISTINCT ON (question_version_id) question_version_id AS question, " + COLUMNS
                        + " FROM lesson_writing_submissions WHERE user_id = ? AND practice_attempt_id = ? "
                        + "ORDER BY question_version_id, submitted_at DESC, id",
                (RowCallbackHandler) row -> latest.put(row.getObject("question", UUID.class), submission(row, 0)),
                userId, practiceAttemptId);
        return latest;
    }

    @Override
    public Optional<WritingSubmission> firstGradedForPractice(UUID userId, UUID practiceAttemptId, UUID questionVersionId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE user_id = ? "
                        + "AND practice_attempt_id = ? AND question_version_id = ? AND status = 'GRADED' "
                        + "ORDER BY graded_at, id LIMIT 1",
                this::submission, userId, practiceAttemptId, questionVersionId).stream().findFirst();
    }

    @Override
    public Optional<WritingSubmission> latestFailedForReview(UUID userId, UUID reviewId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE id = ("
                        + "SELECT w.id FROM lesson_writing_submissions w "
                        + "JOIN practice_attempts a ON a.id = w.practice_attempt_id AND a.user_id = w.user_id "
                        + "JOIN review_sets s ON s.package_id = a.package_id AND s.user_id = a.user_id "
                        + "WHERE w.user_id = ? AND s.review_item_id = ? AND s.passed = FALSE AND w.status = 'GRADED' "
                        + "ORDER BY s.submitted_at DESC, w.graded_at, w.id LIMIT 1)",
                this::submission, userId, reviewId).stream().findFirst();
    }

    @Override
    public boolean save(WritingSubmission submission) {
        boolean written = submission.isNew() ? insert(submission) : update(submission);
        if (written) submission.persisted();
        return written;
    }

    private boolean insert(WritingSubmission submission) {
        return jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO lesson_writing_submissions (id, user_id, lesson_id, block_id, question_version_id,
                    knowledge_point_ids, request_id, essay_text, word_count, prompt_snapshot, status, point_cost,
                grading_started_at, submitted_at, source, practice_attempt_id, prompt_version, previous_submission_id,
                    revision_no, essay_hash, question_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
            Timestamp started = Timestamp.from(submission.gradingStartedAt());
            statement.setObject(1, submission.id());
            statement.setObject(2, submission.userId());
            statement.setObject(3, submission.lessonId());
            statement.setObject(4, submission.blockId());
            statement.setObject(5, submission.prompt().questionVersionId());
            statement.setArray(6, connection.createArrayOf("uuid", submission.prompt().knowledgePointIds().toArray()));
            statement.setObject(7, submission.requestId());
            statement.setString(8, submission.essayText());
            statement.setInt(9, submission.wordCount());
            statement.setString(10, write(submission.prompt()));
            statement.setString(11, submission.status().name());
            statement.setInt(12, submission.pointCost());
            statement.setTimestamp(13, started);
            statement.setTimestamp(14, started);
            statement.setString(15, submission.isFree() ? "FREE_WRITING"
                    : submission.practiceAttemptId() == null ? "LESSON_BLOCK" : "PRACTICE_ITEM");
            statement.setObject(16, submission.practiceAttemptId());
            statement.setString(17, submission.promptVersion());
            statement.setObject(18, submission.previousSubmissionId());
            statement.setInt(19, submission.revisionNo());
            statement.setString(20, com.ieltspath.learning.domain.staff.service.AnomalyRules.essayHash(submission.essayText()));
            statement.setObject(21, submission.prompt().questionId());
            return statement;
        }) == 1;
    }

    @Override
    public List<WritingSubmission> claimGrading(int limit, java.time.Instant now, java.time.Instant leaseBefore,
                                                int maxAttempts) {
        return jdbc.query("UPDATE lesson_writing_submissions SET claimed_at = ?, grading_attempts = grading_attempts + 1 "
                        + "WHERE id IN (SELECT id FROM lesson_writing_submissions WHERE status = 'GRADING' "
                        + "AND grading_request_id IS NULL AND grading_attempts < ? AND (claimed_at IS NULL OR claimed_at < ?) "
                        + "ORDER BY grading_started_at, id LIMIT ? FOR UPDATE SKIP LOCKED) RETURNING " + COLUMNS,
                this::submission, Timestamp.from(now), maxAttempts, Timestamp.from(leaseBefore), limit);
    }

    @Override
    public Optional<WritingSubmission> lockUnsentGrading(java.time.Instant leaseBefore) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions WHERE status = 'GRADING' "
                        + "AND grading_request_id IS NULL AND (claimed_at IS NULL OR claimed_at < ?) "
                        + "ORDER BY grading_started_at, id LIMIT 1 FOR UPDATE SKIP LOCKED",
                this::submission, Timestamp.from(leaseBefore)).stream().findFirst();
    }

    @Override
    public int failUnfinishedGrading(java.time.Instant leaseBefore, int maxAttempts, String failureCode) {
        return jdbc.update("""
                UPDATE lesson_writing_submissions SET status = 'FAILED', failure_code = ?
                WHERE status = 'GRADING' AND grading_request_id IS NULL AND grading_attempts >= ? AND claimed_at < ?
                """, failureCode, maxAttempts, Timestamp.from(leaseBefore));
    }

    /**
     * Compare-and-set on the status the submission was loaded with. A submission sent again (FAILED to GRADING) starts a
     * new round of claims, and is no longer tied to its earlier request to grading-service.
     */
    private boolean update(WritingSubmission submission) {
        WritingGrade grade = submission.grade();
        return jdbc.update("""
                UPDATE lesson_writing_submissions SET point_cost = ?, status = ?, failure_code = ?, result = CAST(? AS jsonb),
                overall_band = ?, passed = ?, debit_ledger_entry_id = ?, grading_started_at = ?, prompt_version = ?,
                graded_at = CASE WHEN ? = 'GRADED' THEN COALESCE(graded_at, clock_timestamp()) ELSE graded_at END,
                claimed_at = CASE WHEN ? = 'GRADING' AND status <> 'GRADING' THEN NULL ELSE claimed_at END,
                grading_attempts = CASE WHEN ? = 'GRADING' AND status <> 'GRADING' THEN 0 ELSE grading_attempts END,
                grading_request_id = CASE WHEN ? = 'GRADING' AND status <> 'GRADING' THEN NULL ELSE grading_request_id END
                WHERE id = ? AND status = ?
                """, submission.pointCost(), submission.status().name(), submission.failureCode(),
                grade == null ? null : write(new StoredGrade(grade.criteria(), grade.corrections(), grade.summary(),
                        grade.studyPoints(), grade.judgmentVersion(), grade.model(), grade.bandLimits(), grade.priorities(),
                        grade.errorExamples(), grade.task1Checks(), grade.task2Checks(),
                        grade.taskKnowledgePointJudgments(), grade.checklist(), grade.rewrite())),
                submission.overallBand(), submission.passed(), submission.ledgerEntryId(),
                Timestamp.from(submission.gradingStartedAt()), submission.promptVersion(), submission.status().name(),
                submission.status().name(), submission.status().name(), submission.status().name(), submission.id(),
                submission.persistedStatus().name()) == 1;
    }

    @Override
    public boolean blockPassed(UUID userId, UUID blockId, UUID excludeId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM lesson_writing_submissions WHERE user_id = ? AND block_id = ?
                AND status = 'GRADED' AND passed AND id <> ?)
                """, Boolean.class, userId, blockId, excludeId));
    }

    @Override
    public Set<UUID> doneBlocks(UUID userId, Collection<UUID> blockIds) {
        if (blockIds.isEmpty()) return Set.of();
        Set<UUID> done = new HashSet<>();
        jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    SELECT DISTINCT s.block_id FROM lesson_writing_submissions s
                    WHERE s.user_id = ? AND s.block_id = ANY (?)
                      AND (s.status = 'GRADED' OR (s.status = 'AWAITING_EXAMINER' AND EXISTS (
                           SELECT 1 FROM human_review_requests r WHERE r.submission_id = s.id AND r.closed_at IS NULL)))
                    """);
            statement.setObject(1, userId);
            statement.setArray(2, connection.createArrayOf("uuid", blockIds.toArray()));
            return statement;
        }, (RowCallbackHandler) row -> done.add(row.getObject("block_id", UUID.class)));
        return done;
    }

    /** Reads only what progress needs: the stored grade, never the essay text or the prompt. */
    @Override
    public List<WritingProgressEssay> findFirstGradedEssays(UUID userId, String task, int limit) {
        return jdbc.query("""
                SELECT id, source, graded_at, overall_band, prompt_version, result::text AS result
                FROM lesson_writing_submissions
                WHERE user_id = ? AND status = 'GRADED' AND revision_no = 1 AND prompt_snapshot->>'task' = ?
                ORDER BY graded_at DESC
                LIMIT ?
                """, (row, rowNumber) -> {
            StoredGrade stored = read(row.getString("result"), StoredGrade.class);
            return new WritingProgressEssay(row.getObject("id", UUID.class), row.getString("source"),
                    row.getTimestamp("graded_at").toInstant(), row.getBigDecimal("overall_band"),
                    row.getString("prompt_version"),
                    stored == null || stored.criteria() == null ? List.of() : stored.criteria(),
                    stored == null || stored.corrections() == null ? List.of() : stored.corrections());
        }, userId, task, limit);
    }

    @Override
    public Map<UUID, BlockSummary> summarizeBlocks(UUID userId, Collection<UUID> blockIds) {
        if (blockIds.isEmpty()) return Map.of();
        Map<UUID, BlockSummary> summaries = new HashMap<>();
        jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    SELECT DISTINCT ON (block_id) block_id, id, status, overall_band, passed, failure_code,
                    (EXISTS (SELECT 1 FROM examiner_fallback_sends f WHERE f.submission_id=lesson_writing_submissions.id)
                     AND NOT EXISTS (SELECT 1 FROM human_review_requests r WHERE r.submission_id=lesson_writing_submissions.id)) AS fallback_pending,
                    bool_or(status = 'GRADED' AND passed) OVER (PARTITION BY block_id) AS block_passed
                    FROM lesson_writing_submissions WHERE user_id = ? AND block_id = ANY (?)
                    AND NOT (status = 'AWAITING_EXAMINER'
                        AND NOT EXISTS (SELECT 1 FROM human_review_requests r WHERE r.submission_id=lesson_writing_submissions.id)
                        AND NOT EXISTS (SELECT 1 FROM examiner_fallback_sends f WHERE f.submission_id=lesson_writing_submissions.id))
                    ORDER BY block_id, submitted_at DESC, id
                    """);
            statement.setObject(1, userId);
            statement.setArray(2, connection.createArrayOf("uuid", blockIds.toArray()));
            return statement;
        }, row -> {
            WritingSubmissionStatus status = WritingSubmissionStatus.valueOf(row.getString("status"));
            boolean graded = status == WritingSubmissionStatus.GRADED;
            summaries.put(row.getObject("block_id", UUID.class), new BlockSummary(row.getObject("id", UUID.class),
                    status, graded ? row.getBigDecimal("overall_band") : null,
                    graded ? (Boolean) row.getObject("passed") : null, row.getBoolean("block_passed"),
                    row.getString("failure_code"), row.getBoolean("fallback_pending")));
        });
        return summaries;
    }

    private WritingSubmission submission(ResultSet row, int index) throws SQLException {
        StoredGrade stored = read(row.getString("result"), StoredGrade.class);
        var band = row.getBigDecimal("overall_band");
        UUID previous = row.getObject("previous_submission_id", UUID.class);
        WritingSubmission restored = WritingSubmission.restore(row.getObject("id", UUID.class), row.getObject("user_id", UUID.class),
                row.getObject("lesson_id", UUID.class), row.getObject("block_id", UUID.class),
                row.getObject("practice_attempt_id", UUID.class), row.getObject("request_id", UUID.class), row.getString("essay_text"), row.getInt("word_count"),
                read(row.getString("prompt"), EssayPrompt.class), row.getInt("point_cost"),
                WritingSubmissionStatus.valueOf(row.getString("status")), row.getString("failure_code"),
                stored == null ? null : new WritingGrade(stored.criteria(), stored.corrections(), stored.summary(), band,
                        stored.studyPoints(), stored.judgmentVersion(), stored.model(), stored.bandLimits(), stored.priorities(),
                        stored.errorExamples(), stored.task1Checks(), stored.task2Checks(),
                        stored.taskKnowledgePointJudgments(), stored.checklist(), stored.rewrite()),
                row.getString("prompt_version"), (Boolean) row.getObject("passed"), row.getObject("debit_ledger_entry_id", UUID.class),
                row.getTimestamp("grading_started_at").toInstant());
        var gradedAt = row.getTimestamp("graded_at");
        restored.gradedAt(gradedAt == null ? null : gradedAt.toInstant());
        restored.gradingRequest(row.getObject("grading_request_id", UUID.class));
        return previous == null ? restored : restored.revising(previous, row.getInt("revision_no"));
    }

    @Override
    public boolean hasActiveRevision(UUID submissionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM lesson_writing_submissions
                WHERE previous_submission_id = ? AND status <> 'FAILED')
                """, Boolean.class, submissionId));
    }

    @Override
    public Optional<WritingSubmission> findGradedRevision(UUID submissionId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM lesson_writing_submissions "
                + "WHERE previous_submission_id = ? AND status = 'GRADED' ORDER BY submitted_at DESC LIMIT 1",
                this::submission, submissionId).stream().findFirst();
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Writing submission could not be serialized", exception);
        }
    }

    private <T> T read(String value, Class<T> type) {
        if (value == null) return null;
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored writing submission is unreadable", exception);
        }
    }

    /**
     * The overall band lives in its own column; the JSON keeps the criteria and feedback. A grade stored before short
     * writing has no {@code checklist} or {@code rewrite}, which read as empty.
     */
    private record StoredGrade(List<WritingGrade.Criterion> criteria, List<WritingGrade.Correction> corrections,
                               String summary, List<WritingGrade.StudyPoint> studyPoints, String judgmentVersion,
                               String model, List<WritingGrade.AppliedBandLimit> bandLimits,
                               List<WritingGrade.Priority> priorities,
                               List<WritingGrade.ErrorExample> errorExamples, WritingGrade.Task1Checks task1Checks,
                               WritingGrade.Task2Checks task2Checks,
                               List<WritingGrade.KnowledgeJudgment> taskKnowledgePointJudgments,
                               List<WritingGrade.ChecklistJudgment> checklist, String rewrite) {}
}
