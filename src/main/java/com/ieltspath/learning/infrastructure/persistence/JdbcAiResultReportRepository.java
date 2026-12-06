package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcAiResultReportRepository implements AiResultReportRepository {
    private static final String COLUMNS = """
            id, user_id, subject_type, subject_id, reason, note, status, fault, resolution_note, resolved_by, resolved_at,
            point_cost, debit_ledger_entry_id, refunded_points, created_at, due_at""";

    private static final RowMapper<AiResultReport> REPORT = (row, index) -> AiResultReport.restore(
            row.getObject("id", UUID.class), row.getObject("user_id", UUID.class),
            AiResultSubjectType.valueOf(row.getString("subject_type")), row.getObject("subject_id", UUID.class),
            AiResultReportReason.valueOf(row.getString("reason")), row.getString("note"),
            AiResultReportStatus.valueOf(row.getString("status")),
            row.getString("fault") == null ? null : AiResultReportFault.valueOf(row.getString("fault")),
            row.getString("resolution_note"),
            row.getObject("resolved_by", UUID.class), instant(row.getTimestamp("resolved_at")),
            row.getInt("point_cost"), row.getObject("debit_ledger_entry_id", UUID.class),
            row.getInt("refunded_points"), row.getTimestamp("created_at").toInstant(),
            row.getTimestamp("due_at").toInstant());

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAiResultReportRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    @Override
    public boolean insert(AiResultReport report) {
        return jdbc.update("""
                INSERT INTO ai_result_reports (id, user_id, subject_type, subject_id, reason, note, point_cost,
                                               debit_ledger_entry_id, created_at, due_at)
                VALUES (:id, :userId, :subjectType, :subjectId, :reason, :note, :pointCost, :ledgerEntryId, :createdAt,
                        :dueAt)
                ON CONFLICT (subject_type, subject_id) DO NOTHING
                """, new MapSqlParameterSource().addValue("id", report.id()).addValue("userId", report.userId())
                .addValue("subjectType", report.subjectType().name()).addValue("subjectId", report.subjectId())
                .addValue("reason", report.reason().name()).addValue("note", report.note())
                .addValue("pointCost", report.pointCost()).addValue("ledgerEntryId", report.debitLedgerEntryId())
                .addValue("createdAt", Timestamp.from(report.createdAt()))
                .addValue("dueAt", Timestamp.from(report.dueAt()))) == 1;
    }

    @Override
    public Optional<AiResultReport> findById(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM ai_result_reports WHERE id = :id",
                new MapSqlParameterSource("id", id), REPORT).stream().findFirst();
    }

    @Override
    public Optional<AiResultReport> findForUpdate(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM ai_result_reports WHERE id = :id FOR UPDATE",
                new MapSqlParameterSource("id", id), REPORT).stream().findFirst();
    }

    @Override
    public Optional<AiResultReport> findBySubject(AiResultSubjectType subjectType, UUID subjectId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM ai_result_reports "
                        + "WHERE subject_type = :subjectType AND subject_id = :subjectId",
                new MapSqlParameterSource("subjectType", subjectType.name()).addValue("subjectId", subjectId),
                REPORT).stream().findFirst();
    }

    @Override
    public List<Listing> findByUser(UUID userId, int limit, int offset) {
        // The preview is read in the same statement: the writing prompt snapshot, the title the Speaking submission kept, or
        // the stem of the essay in the request of the grading job, which also names the attempt of an Assessment essay.
        return jdbc.query("SELECT " + COLUMNS + ", " + """
                CASE subject_type
                    WHEN 'WRITING_SUBMISSION' THEN (SELECT left(s.prompt_snapshot ->> 'stem', 200)
                        FROM lesson_writing_submissions s WHERE s.id = r.subject_id AND s.user_id = r.user_id)
                    WHEN 'SPEAKING_SUBMISSION' THEN (SELECT left(p.prompt_snapshot ->> 'title', 200)
                        FROM speaking_submissions p WHERE p.id = r.subject_id AND p.user_id = r.user_id)
                    WHEN 'ASSESSMENT_ESSAY' THEN (SELECT left(i.item ->> 'stem', 200)
                        FROM essay_grading_jobs j
                        CROSS JOIN LATERAL jsonb_array_elements(j.payload -> 'data' -> 'items') AS i(item)
                        WHERE j.user_id = r.user_id AND i.item ->> 'attempt_item_id' = r.subject_id::text LIMIT 1)
                    WHEN 'PLACEMENT_SPEAKING' THEN (SELECT left(j.payload -> 'data' -> 'items' -> 0 ->> 'question', 200)
                        FROM placement_speaking_jobs j WHERE j.attempt_id = r.subject_id AND j.user_id = r.user_id)
                END AS prompt_preview,
                CASE subject_type WHEN 'ASSESSMENT_ESSAY' THEN (SELECT j.attempt_id
                        FROM essay_grading_jobs j
                        CROSS JOIN LATERAL jsonb_array_elements(j.payload -> 'data' -> 'items') AS i(item)
                        WHERE j.user_id = r.user_id AND i.item ->> 'attempt_item_id' = r.subject_id::text LIMIT 1)
                    WHEN 'PLACEMENT_SPEAKING' THEN r.subject_id
                END AS attempt_id
                FROM ai_result_reports r WHERE user_id = :userId
                ORDER BY created_at DESC, id LIMIT :limit OFFSET :offset
                """, new MapSqlParameterSource("userId", userId).addValue("limit", limit).addValue("offset", offset),
                (row, index) -> new Listing(REPORT.mapRow(row, index), row.getString("prompt_preview"),
                        row.getObject("attempt_id", UUID.class)));
    }

    @Override
    public long countSentSince(UUID userId, Instant since) {
        Long sent = jdbc.queryForObject("SELECT count(*) FROM ai_result_reports WHERE user_id = :userId "
                + "AND created_at >= :since", new MapSqlParameterSource("userId", userId)
                .addValue("since", Timestamp.from(since)), Long.class);
        return sent == null ? 0 : sent;
    }

    @Override
    public java.util.Set<UUID> acceptedForScore(UUID userId, java.util.Collection<UUID> subjectIds) {
        if (subjectIds.isEmpty()) return java.util.Set.of();
        return new java.util.HashSet<>(jdbc.queryForList("SELECT subject_id FROM ai_result_reports "
                + "WHERE user_id = :userId AND status = 'ACCEPTED' AND fault = 'SCORE' AND subject_id IN (:ids)",
                new MapSqlParameterSource("userId", userId).addValue("ids", subjectIds), UUID.class));
    }

    @Override
    public boolean saveResolution(AiResultReport report) {
        return jdbc.update("""
                UPDATE ai_result_reports SET status = :status, fault = :fault, resolution_note = :resolutionNote,
                    resolved_by = :resolvedBy, resolved_at = :resolvedAt, refunded_points = :refundedPoints
                WHERE id = :id AND status = 'PENDING'
                """, new MapSqlParameterSource().addValue("id", report.id()).addValue("status", report.status().name())
                .addValue("fault", report.fault() == null ? null : report.fault().name())
                .addValue("resolutionNote", report.resolutionNote()).addValue("resolvedBy", report.resolvedBy())
                .addValue("resolvedAt", Timestamp.from(report.resolvedAt()))
                .addValue("refundedPoints", report.refundedPoints())) == 1;
    }
}
