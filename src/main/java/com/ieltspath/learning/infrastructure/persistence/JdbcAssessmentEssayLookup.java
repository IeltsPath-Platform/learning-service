package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public class JdbcAssessmentEssayLookup implements AssessmentEssayLookup {
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAssessmentEssayLookup(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<EssayRecord> find(UUID userId, UUID attemptItemId) {
        return jdbc.query("""
                SELECT attempt_id, status, completed_at, question_version_id, stem, result::text AS graded_item
                FROM assessment_essays WHERE user_id = :userId AND attempt_item_id = :attemptItemId
                LIMIT 1
                """, new MapSqlParameterSource().addValue("userId", userId)
                .addValue("attemptItemId", attemptItemId), (row, index) -> new EssayRecord(
                row.getObject("attempt_id", UUID.class), row.getObject("question_version_id", UUID.class),
                row.getString("stem"), row.getString("status"), row.getString("graded_item"),
                row.getTimestamp("completed_at") == null ? null : row.getTimestamp("completed_at").toInstant()))
                .stream().findFirst();
    }

    @Override
    public Optional<EvidenceKey> findEvidenceKey(UUID userId, UUID attemptId, UUID questionVersionId) {
        return jdbc.query("""
                SELECT v.result_version, v.result_id, e.source_reference_id AS item_result_id, e.knowledge_point_ids
                FROM assessment_result_versions v
                JOIN question_attempt_events e ON e.user_id = v.user_id AND e.attempt_id = v.attempt_id
                     AND e.source = 'assessment' AND e.question_version_id = :questionVersionId
                WHERE v.user_id = :userId AND v.attempt_id = :attemptId
                LIMIT 1
                """, new MapSqlParameterSource().addValue("userId", userId).addValue("attemptId", attemptId)
                .addValue("questionVersionId", questionVersionId), (row, index) -> new EvidenceKey(
                row.getInt("result_version"), row.getObject("result_id", UUID.class),
                row.getObject("item_result_id", UUID.class), uuids(row.getArray("knowledge_point_ids"))))
                .stream().findFirst();
    }

    @Override
    public Set<UUID> essayQuestionVersions(UUID userId, UUID attemptId) {
        return new HashSet<>(jdbc.query("""
                SELECT DISTINCT question_version_id FROM assessment_essays
                WHERE user_id = :userId AND attempt_id = :attemptId AND question_version_id IS NOT NULL
                """, new MapSqlParameterSource().addValue("userId", userId).addValue("attemptId", attemptId),
                (row, index) -> row.getObject("question_version_id", UUID.class)));
    }

    @Override
    public List<String> results(UUID userId, UUID attemptId) {
        return jdbc.query("""
                SELECT result::text AS result FROM assessment_essays
                WHERE user_id = :userId AND attempt_id = :attemptId AND result IS NOT NULL
                ORDER BY position, task, attempt_item_id
                """, new MapSqlParameterSource().addValue("userId", userId).addValue("attemptId", attemptId),
                (row, index) -> row.getString("result"));
    }

    private static List<UUID> uuids(Array array) throws SQLException {
        List<UUID> ids = new ArrayList<>();
        if (array == null) return ids;
        for (Object id : (Object[]) array.getArray()) ids.add(UUID.fromString(id.toString()));
        return ids;
    }
}
