package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.assessment.aggregate.PracticeTestAssignment;
import com.ieltspath.learning.domain.assessment.repository.PracticeTestAssignmentRepository;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Repository
public class JdbcPracticeTestAssignmentRepository implements PracticeTestAssignmentRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public JdbcPracticeTestAssignmentRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc=jdbc; }
    private static final RowMapper<PracticeTestAssignment> ROW = (r,i) -> PracticeTestAssignment.restore(
            r.getObject("id",UUID.class),r.getObject("user_id",UUID.class),r.getObject("course_id",UUID.class),
            r.getObject("package_id",UUID.class),r.getObject("package_version_id",UUID.class),
            r.getTimestamp("assigned_at").toInstant(),r.getObject("consumed_attempt_id",UUID.class),
            r.getTimestamp("consumed_at")==null ? null : r.getTimestamp("consumed_at").toInstant(),r.getBigDecimal("percent"),
            r.getBoolean("awaiting_examiner"));
    @Override public List<PracticeTestAssignment> findByCourse(UUID userId,UUID courseId) {
        return jdbc.query("SELECT * FROM practice_test_assignments WHERE user_id=:user AND course_id=:course ORDER BY assigned_at,id",
                Map.of("user",userId,"course",courseId),ROW);
    }
    @Override public Optional<PracticeTestAssignment> find(UUID userId,UUID packageId) {
        return jdbc.query("SELECT * FROM practice_test_assignments WHERE user_id=:user AND package_id=:package",
                Map.of("user",userId,"package",packageId),ROW).stream().findFirst();
    }
    @Override public Optional<PracticeTestAssignment> findOpenForAttempt(UUID userId,UUID versionId,Instant completedAt) {
        return jdbc.query("""
                SELECT * FROM practice_test_assignments WHERE user_id=:user AND package_version_id=:version
                AND consumed_attempt_id IS NULL AND assigned_at<=:completed ORDER BY assigned_at,id LIMIT 1 FOR UPDATE
                """,Map.of("user",userId,"version",versionId,"completed",Timestamp.from(completedAt)),ROW).stream().findFirst();
    }
    @Override public boolean isConsumedBy(UUID userId,UUID attemptId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM practice_test_assignments WHERE user_id=:user AND consumed_attempt_id=:attempt)",
                Map.of("user",userId,"attempt",attemptId),Boolean.class));
    }
    @Override public void save(PracticeTestAssignment a) {
        jdbc.update("""
                INSERT INTO practice_test_assignments(id,user_id,course_id,package_id,package_version_id,assigned_at,
                    consumed_attempt_id,consumed_at,percent,awaiting_examiner)
                VALUES (:id,:user,:course,:package,:version,:assigned,:attempt,:consumed,:percent,:awaiting)
                ON CONFLICT (user_id,package_id) DO UPDATE SET consumed_attempt_id=EXCLUDED.consumed_attempt_id,
                    consumed_at=EXCLUDED.consumed_at,percent=EXCLUDED.percent,awaiting_examiner=EXCLUDED.awaiting_examiner
                WHERE practice_test_assignments.id=EXCLUDED.id AND practice_test_assignments.consumed_attempt_id IS NULL
                """,new MapSqlParameterSource("id",a.id()).addValue("user",a.userId()).addValue("course",a.courseId())
                .addValue("package",a.packageId()).addValue("version",a.packageVersionId())
                .addValue("assigned",Timestamp.from(a.assignedAt())).addValue("attempt",a.consumedAttemptId())
                .addValue("consumed",a.consumedAt()==null?null:Timestamp.from(a.consumedAt())).addValue("percent",a.percent())
                .addValue("awaiting",a.awaitingExaminer()));
    }

    @Override public Optional<PracticeTestAssignment> findConsumedBy(UUID userId, UUID attemptId) {
        return jdbc.query("SELECT * FROM practice_test_assignments WHERE user_id=:user AND consumed_attempt_id=:attempt FOR UPDATE",
                Map.of("user", userId, "attempt", attemptId), ROW).stream().findFirst();
    }

    @Override public void updateResult(PracticeTestAssignment assignment) {
        int changed = jdbc.update("""
                UPDATE practice_test_assignments SET percent=:percent, awaiting_examiner=:awaiting
                WHERE id=:id AND user_id=:user AND consumed_attempt_id=:attempt AND awaiting_examiner
                """, new MapSqlParameterSource("id", assignment.id()).addValue("user", assignment.userId())
                .addValue("attempt", assignment.consumedAttemptId()).addValue("percent", assignment.percent())
                .addValue("awaiting", assignment.awaitingExaminer()));
        if (changed != 1) throw new IllegalStateException("Không thể cập nhật điểm đề luyện đang chờ chấm.");
    }
}
