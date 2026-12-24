package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingGradingMode;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcSpeakingSubmissionRepository implements SpeakingSubmissionRepository {
    private static final String SUBMISSION_COLUMNS = """
            id, user_id, request_id, package_version_id, scope, status, point_cost, consent_at, failure_code,
            created_at, updated_at, queued_at, result::text AS result_json, overall_band, debit_ledger_entry_id,
            rubric_code, rubric_version, prompt_checksum, prompt_version, grading_attempts, grading_started_at,
            graded_at, rubric_snapshot::text AS rubric_snapshot_json, lesson_id, practice_attempt_id,
            prompt_snapshot->>'title' AS test_title, grading_mode""";
    private static final String RECORDING_COLUMNS = """
            submission_id, question_version_id, section_id, part_no, question_no, attempt, object_key, content_type,
            size_bytes, duration_ms, uploaded_at, question_text""";

    /** How much longer than the retention window an answer waiting for its examiner is kept. */
    private static final java.time.Duration EXAMINER_GRACE = java.time.Duration.ofDays(30);

    /** The submissions that wait for a grade: new, due for another try, or left by a grading that stopped. */
    private static final String AWAITING_GRADE = "(status = 'QUEUED' OR (status = 'FAILED_RETRYABLE' AND updated_at < ?) "
            + "OR (status IN ('ANALYZING', 'GRADING') AND updated_at < ?)) AND NOT EXISTS ("
            + "SELECT 1 FROM speaking_grading_requests r WHERE r.submission_id = speaking_submissions.id)";

    private final JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Value("${learning.speaking.retention-days:90}")
    private int retentionDays = 90;
    @org.springframework.beans.factory.annotation.Value("${learning.speaking.fallback-closed-retention-hours:96}")
    private int closedRetentionHours = 96;
    private static final ObjectMapper JSON = new ObjectMapper();

    public JdbcSpeakingSubmissionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<SpeakingSubmission> findByRequestId(UUID requestId) {
        return load("WHERE request_id = ?", requestId).stream().findFirst();
    }

    @Override
    public Optional<SpeakingSubmission> findById(UUID id) {
        return load("WHERE id = ?", id).stream().findFirst();
    }

    @Override
    public Optional<SpeakingSubmission> findOwned(UUID id, UUID userId) {
        return load("WHERE id = ? AND user_id = ?", id, userId).stream().findFirst();
    }

    @Override
    public List<SpeakingSubmission> findAwaitingExaminer(UUID userId, UUID packageVersionId) {
        return load("WHERE user_id = ? AND package_version_id = ? AND status = 'AWAITING_EXAMINER' ORDER BY created_at DESC",
                userId, packageVersionId);
    }

    @Override
    public Optional<SpeakingSubmission> findLatestForAttempt(UUID userId, UUID practiceAttemptId) {
        return load("WHERE user_id = ? AND practice_attempt_id = ? ORDER BY created_at DESC LIMIT 1", userId,
                practiceAttemptId).stream().findFirst();
    }

    @Override
    public Optional<SpeakingSubmission> findForUpdate(UUID id) {
        return load("WHERE id = ? FOR UPDATE", id).stream().findFirst();
    }

    @Override
    public List<SpeakingSubmission> findActive(UUID userId) {
        return load("WHERE user_id = ? AND status IN ('UPLOADING', 'QUEUED', 'ANALYZING', 'GRADING', 'PAYMENT_PENDING', 'FAILED_RETRYABLE') "
                + "ORDER BY created_at", userId);
    }

    @Override
    public Optional<SpeakingSubmission> claimNext(Instant staleBefore, Instant retryBefore, int maxAttempts) {
        Timestamp staleCutoff = Timestamp.from(staleBefore);
        Timestamp retryCutoff = Timestamp.from(retryBefore);
        jdbc.update("UPDATE speaking_submissions SET status='NEEDS_EXAMINER', failure_code='MAX_ATTEMPTS_REACHED', "
                        + "updated_at=CURRENT_TIMESTAMP WHERE grading_attempts >= ? AND " + AWAITING_GRADE,
                maxAttempts, retryCutoff, staleCutoff);
        List<UUID> ids = jdbc.query("""
                WITH candidate AS (
                    SELECT id FROM speaking_submissions WHERE
                """ + AWAITING_GRADE + """

                    ORDER BY queued_at NULLS LAST, created_at
                    FOR UPDATE SKIP LOCKED LIMIT 1
                )
                UPDATE speaking_submissions s SET
                    status = 'ANALYZING',
                    failure_code = NULL,
                    grading_attempts = s.grading_attempts + 1,
                    grading_started_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
                FROM candidate WHERE s.id = candidate.id
                RETURNING s.id
                """, (rs, row) -> rs.getObject(1, UUID.class), retryCutoff, staleCutoff);
        return ids.stream().findFirst().flatMap(this::findById);
    }

    @Override
    public List<Unsent> findUnsent(Instant staleBefore, Instant retryBefore, int limit) {
        return jdbc.query("SELECT id, user_id FROM speaking_submissions WHERE " + AWAITING_GRADE
                        + " ORDER BY queued_at NULLS LAST, created_at LIMIT ?",
                (rs, row) -> new Unsent(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)),
                Timestamp.from(retryBefore), Timestamp.from(staleBefore), limit);
    }

    @Override
    public Optional<SpeakingSubmission> lockUnsent(UUID id, Instant staleBefore, Instant retryBefore) {
        return load("WHERE id = ? AND " + AWAITING_GRADE + " FOR UPDATE SKIP LOCKED", id, Timestamp.from(retryBefore),
                Timestamp.from(staleBefore)).stream().findFirst();
    }

    @Override
    public void touch(UUID id) {
        jdbc.update("UPDATE speaking_submissions SET updated_at = CURRENT_TIMESTAMP "
                + "WHERE id = ? AND status IN ('ANALYZING', 'GRADING')", id);
    }

    @Override
    public Optional<String> findGradingContext(UUID submissionId) {
        return jdbc.query("SELECT context::text FROM speaking_grading_contexts WHERE submission_id = ?",
                (rs, row) -> rs.getString(1), submissionId).stream().findFirst();
    }

    @Override
    public void saveGradingContext(UUID submissionId, String contextJson) {
        jdbc.update("""
                INSERT INTO speaking_grading_contexts (submission_id, context) VALUES (?, CAST(? AS JSONB))
                ON CONFLICT (submission_id) DO NOTHING
                """, submissionId, contextJson);
    }

    @Override
    public Optional<String> findAnalysis(UUID submissionId, UUID questionVersionId) {
        return jdbc.query("SELECT result::text FROM speaking_analyses WHERE submission_id=? AND question_version_id=? "
                        + "AND status='ANALYZED'", (rs, row) -> rs.getString(1), submissionId, questionVersionId)
                .stream().findFirst();
    }

    @Override
    public void saveAnalysis(UUID submissionId, UUID questionVersionId, String analysisJson) {
        jdbc.update("""
                INSERT INTO speaking_analyses (submission_id, question_version_id, status, result, updated_at)
                VALUES (?, ?, 'ANALYZED', CAST(? AS JSONB), CURRENT_TIMESTAMP)
                ON CONFLICT (submission_id, question_version_id) DO UPDATE
                    SET status='ANALYZED', result=EXCLUDED.result, updated_at=CURRENT_TIMESTAMP
                """, submissionId, questionVersionId, analysisJson);
    }

    @Override
    public List<SpeakingSubmission> findExpiredBefore(Instant cutoff, int limit) {
        // An answer waiting for its examiner is kept longer than the others: the examiner needs the recordings until the
        // review is over.
        return load("WHERE " + expiryCondition() + " ORDER BY created_at LIMIT ?",
                Timestamp.from(cutoff), Timestamp.from(cutoff.minus(EXAMINER_GRACE)),
                Timestamp.from(closedCutoff(cutoff)), limit);
    }

    @Override
    public boolean deleteExpired(UUID id, Instant cutoff) {
        return jdbc.update("DELETE FROM speaking_submissions WHERE id=? AND " + expiryCondition(), id,
                Timestamp.from(cutoff), Timestamp.from(cutoff.minus(EXAMINER_GRACE)), Timestamp.from(closedCutoff(cutoff))) == 1;
    }

    private Instant closedCutoff(Instant cutoff) {
        return cutoff.plusSeconds(retentionDays * 86400L).minusSeconds(closedRetentionHours * 3600L);
    }

    private static String expiryCondition() {
        return "created_at < ? AND (status <> 'AWAITING_EXAMINER' OR created_at < ? "
                + "OR EXISTS (SELECT 1 FROM examiner_fallback_sends f WHERE f.submission_id=speaking_submissions.id "
                + "AND f.completed_at IS NOT NULL)) "
                + "AND NOT (status='AWAITING_EXAMINER' AND EXISTS (SELECT 1 FROM examiner_fallback_sends f "
                + "WHERE f.submission_id=speaking_submissions.id AND f.closed_at IS NULL AND f.completed_at IS NULL)) "
                + "AND NOT EXISTS (SELECT 1 FROM examiner_fallback_sends f WHERE f.submission_id=speaking_submissions.id "
                + "AND NOT f.released AND f.closed_at >= ?)";
    }

    /** Eligibility is rechecked under the learner lock before any file can be removed. */
    @org.springframework.transaction.annotation.Transactional
    public boolean preparePurge(UUID id, Instant cutoff) {
        var users = jdbc.queryForList("SELECT user_id FROM speaking_submissions WHERE id=?", UUID.class, id);
        if (users.isEmpty()) return false;
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtext(?))", Boolean.class,
                users.getFirst().toString()))) return false;
        var expired = load("WHERE id=? AND " + expiryCondition() + " FOR UPDATE SKIP LOCKED", id,
                Timestamp.from(cutoff), Timestamp.from(cutoff.minus(EXAMINER_GRACE)), Timestamp.from(closedCutoff(cutoff)));
        if (expired.isEmpty()) return false;
        var keys = expired.getFirst().recordings().stream().map(SpeakingRecording::objectKey).filter(java.util.Objects::nonNull).toList();
        jdbc.update("INSERT INTO speaking_recording_purges(submission_id,object_keys) VALUES (?,CAST(? AS jsonb)) ON CONFLICT DO NOTHING", id, json(keys));
        return deleteExpired(id, cutoff);
    }

    @org.springframework.transaction.annotation.Transactional
    public List<RecordingPurge> claimRecordingPurges(Instant now, int limit) {
        return jdbc.query("""
                WITH candidates AS (
                    SELECT submission_id FROM speaking_recording_purges WHERE available_at<=?
                    ORDER BY available_at,submission_id LIMIT ? FOR UPDATE SKIP LOCKED
                ) UPDATE speaking_recording_purges p SET available_at=? FROM candidates c
                  WHERE p.submission_id=c.submission_id RETURNING p.submission_id,p.object_keys::text
                """, (rs, row) -> {
                    try { return new RecordingPurge(rs.getObject(1, UUID.class), JSON.readValue(rs.getString(2), new TypeReference<List<String>>() {})); }
                    catch (java.io.IOException failure) { throw new IllegalStateException("Danh sách ghi âm cần dọn không hợp lệ.", failure); }
                }, Timestamp.from(now), limit, Timestamp.from(now.plusSeconds(600)));
    }

    public void finishRecordingPurge(UUID id) { jdbc.update("DELETE FROM speaking_recording_purges WHERE submission_id=?", id); }

    @Override
    public void save(SpeakingSubmission submission) {
        if (submission.isNew()) {
            insert(submission);
            submission.persisted();
        } else {
            update(submission);
        }
    }

    /** One query for the submissions and one for all their recordings; the filter is the same for both. */
    private List<SpeakingSubmission> load(String where, Object... args) {
        List<SubmissionRow> rows = jdbc.query("SELECT " + SUBMISSION_COLUMNS + " FROM speaking_submissions " + where,
                (resultSet, row) -> submissionRow(resultSet), args);
        if (rows.isEmpty()) return List.of();
        Map<UUID, List<SpeakingRecording>> recordings = new LinkedHashMap<>();
        for (SubmissionRow row : rows) recordings.put(row.id(), new ArrayList<>());
        String placeholders = String.join(", ", java.util.Collections.nCopies(rows.size(), "?"));
        jdbc.query("SELECT " + RECORDING_COLUMNS + " FROM speaking_recordings WHERE submission_id IN (" + placeholders + ")",
                resultSet -> {
                    recordings.get(resultSet.getObject("submission_id", UUID.class)).add(recording(resultSet));
                },
                rows.stream().map(SubmissionRow::id).toArray());
        List<SpeakingSubmission> submissions = new ArrayList<>();
        for (SubmissionRow row : rows) submissions.add(row.toAggregate(recordings.get(row.id())));
        return submissions;
    }

    private void insert(SpeakingSubmission submission) {
        jdbc.update("""
                INSERT INTO speaking_submissions (id, user_id, request_id, package_version_id, scope, status,
                    point_cost, consent_at, failure_code, created_at, updated_at, queued_at, lesson_id,
                    practice_attempt_id, prompt_snapshot, grading_mode)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSONB), ?)
                """, submission.id(), submission.userId(), submission.requestId(), submission.packageVersionId(),
                submission.scope().name(), submission.status().name(), submission.pointCost(),
                Timestamp.from(submission.consentAt()), submission.failureCode(),
                Timestamp.from(submission.createdAt()), Timestamp.from(submission.updatedAt()),
                timestamp(submission.queuedAt()), submission.lessonId(), submission.practiceAttemptId(),
                submission.testTitle() == null ? null : json(Map.of("title", submission.testTitle())),
                submission.gradingMode().name());
        jdbc.batchUpdate("""
                INSERT INTO speaking_recordings (submission_id, question_version_id, section_id, part_no, question_no,
                    attempt, object_key, content_type, size_bytes, duration_ms, uploaded_at, question_text)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, submission.recordings(), submission.recordings().size(), (statement, recording) -> {
            statement.setObject(1, submission.id());
            statement.setObject(2, recording.questionVersionId());
            statement.setObject(3, recording.sectionId());
            statement.setInt(4, recording.partNo());
            statement.setInt(5, recording.questionNo());
            statement.setInt(6, recording.attempt());
            statement.setString(7, recording.objectKey());
            statement.setString(8, recording.contentType());
            statement.setObject(9, recording.isUploaded() ? recording.sizeBytes() : null);
            statement.setObject(10, recording.durationMs());
            statement.setTimestamp(11, timestamp(recording.uploadedAt()));
            statement.setString(12, recording.questionText());
        });
    }

    private void update(SpeakingSubmission submission) {
        jdbc.update("""
                UPDATE speaking_submissions SET point_cost = ?, grading_mode = ?, status = ?, failure_code = ?, updated_at = ?, queued_at = ?,
                    result = CAST(? AS JSONB), overall_band = ?, debit_ledger_entry_id = ?, rubric_code = ?,
                    rubric_version = ?, prompt_checksum = ?, prompt_version = ?, grading_attempts = ?,
                    grading_started_at = ?, graded_at = ?, rubric_snapshot = CAST(? AS JSONB)
                WHERE id = ?
                """, submission.pointCost(), submission.gradingMode().name(), submission.status().name(), submission.failureCode(), Timestamp.from(submission.updatedAt()),
                timestamp(submission.queuedAt()), json(submission.result()), submission.overallBand(),
                submission.debitLedgerEntryId(), submission.rubricCode(), submission.rubricVersion(),
                submission.promptChecksum(), submission.promptVersion(), submission.gradingAttempts(),
                timestamp(submission.gradingStartedAt()), timestamp(submission.gradedAt()),
                json(submission.rubricSnapshot()), submission.id());
        jdbc.batchUpdate("""
                UPDATE speaking_recordings SET attempt = ?, object_key = ?, content_type = ?, size_bytes = ?,
                    duration_ms = ?, uploaded_at = ?
                WHERE submission_id = ? AND question_version_id = ?
                """, submission.recordings(), submission.recordings().size(), (statement, recording) -> {
            statement.setInt(1, recording.attempt());
            statement.setString(2, recording.objectKey());
            statement.setString(3, recording.contentType());
            statement.setObject(4, recording.isUploaded() ? recording.sizeBytes() : null);
            statement.setObject(5, recording.durationMs());
            statement.setTimestamp(6, timestamp(recording.uploadedAt()));
            statement.setObject(7, submission.id());
            statement.setObject(8, recording.questionVersionId());
        });
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static String json(Object value) {
        if (value == null) return null;
        try { return JSON.writeValueAsString(value); }
        catch (Exception exception) { throw new IllegalArgumentException("Speaking result is not serializable", exception); }
    }

    private static Map<String, Object> readJson(String value) {
        if (value == null) return null;
        try { return JSON.readValue(value, new TypeReference<>() { }); }
        catch (Exception exception) { throw new IllegalStateException("Stored Speaking result is invalid", exception); }
    }

    private static Instant instant(ResultSet resultSet, String column) throws SQLException {
        Timestamp value = resultSet.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static SubmissionRow submissionRow(ResultSet resultSet) throws SQLException {
        String resultJson = resultSet.getString("result_json");
        return new SubmissionRow(resultSet.getObject("id", UUID.class), resultSet.getObject("user_id", UUID.class),
                resultSet.getObject("request_id", UUID.class), resultSet.getObject("package_version_id", UUID.class),
                SpeakingScope.valueOf(resultSet.getString("scope")),
                SpeakingSubmissionStatus.valueOf(resultSet.getString("status")), resultSet.getInt("point_cost"),
                instant(resultSet, "consent_at"), resultSet.getString("failure_code"),
                instant(resultSet, "created_at"), instant(resultSet, "updated_at"), instant(resultSet, "queued_at"),
                readJson(resultJson), resultSet.getBigDecimal("overall_band"),
                resultSet.getObject("debit_ledger_entry_id", UUID.class), resultSet.getString("rubric_code"),
                (Integer) resultSet.getObject("rubric_version"), resultSet.getString("prompt_checksum"),
                resultSet.getString("prompt_version"), resultSet.getInt("grading_attempts"),
                instant(resultSet, "grading_started_at"), instant(resultSet, "graded_at"),
                readJson(resultSet.getString("rubric_snapshot_json")), resultSet.getObject("lesson_id", UUID.class),
                resultSet.getObject("practice_attempt_id", UUID.class), resultSet.getString("test_title"),
                SpeakingGradingMode.valueOf(resultSet.getString("grading_mode")));
    }

    private static SpeakingRecording recording(ResultSet resultSet) throws SQLException {
        // wasNull() answers for the column read just before it, so the duration is read last-but-asked-first.
        int duration = resultSet.getInt("duration_ms");
        Integer durationMs = resultSet.wasNull() ? null : duration;
        return new SpeakingRecording(resultSet.getObject("question_version_id", UUID.class),
                resultSet.getObject("section_id", UUID.class), resultSet.getInt("part_no"),
                resultSet.getInt("question_no"), resultSet.getInt("attempt"), resultSet.getString("object_key"),
                resultSet.getString("content_type"), resultSet.getLong("size_bytes"),
                durationMs, instant(resultSet, "uploaded_at"), resultSet.getString("question_text"));
    }

    private record SubmissionRow(UUID id, UUID userId, UUID requestId, UUID packageVersionId, SpeakingScope scope,
                                 SpeakingSubmissionStatus status, int pointCost, Instant consentAt,
                                 String failureCode, Instant createdAt, Instant updatedAt, Instant queuedAt,
                                 Map<String, Object> result, BigDecimal overallBand, UUID debitLedgerEntryId,
                                 String rubricCode, Integer rubricVersion, String promptChecksum, String promptVersion,
                                 int gradingAttempts, Instant gradingStartedAt, Instant gradedAt,
                                 Map<String, Object> rubricSnapshot, UUID lessonId, UUID practiceAttemptId,
                                 String testTitle, SpeakingGradingMode gradingMode) {
        SpeakingSubmission toAggregate(List<SpeakingRecording> recordings) {
            return SpeakingSubmission.restore(id, userId, requestId, packageVersionId, scope, status, pointCost,
                    consentAt, failureCode, createdAt, updatedAt, queuedAt, recordings, result, overallBand,
                    debitLedgerEntryId, rubricCode, rubricVersion, promptChecksum, promptVersion, gradingAttempts,
                    gradingStartedAt, gradedAt, rubricSnapshot).withCourseContext(lessonId, practiceAttemptId)
                    .withTestTitle(testTitle).withGradingMode(gradingMode);
        }
    }
}
