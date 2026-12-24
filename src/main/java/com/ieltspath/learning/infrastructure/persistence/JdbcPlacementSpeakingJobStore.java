package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.commonobservability.Correlation;
import com.ieltspath.commonobservability.OutboxTraceContext;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@Repository
public class JdbcPlacementSpeakingJobStore implements PlacementSpeakingJobStore {
    private final JdbcTemplate jdbc;

    @Autowired(required = false)
    private OutboxTraceContext traceContext;

    public JdbcPlacementSpeakingJobStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    @Transactional
    public void appendOutbox(UUID id, String eventType, String payload, Instant createdAt) {
        jdbc.update("""
                INSERT INTO placement_speaking_outbox(id,event_type,payload,correlation_id,trace_context,created_at)
                VALUES (?,?,CAST(? AS JSONB),?,?,?)
                ON CONFLICT (id) DO NOTHING
                """, id, eventType, payload, Correlation.current(), traceContext == null ? null : traceContext.capture(),
                Timestamp.from(createdAt));
    }

    @Override
    public void addSent(UUID requestId, UUID attemptId, UUID userId, String payload) {
        jdbc.update("""
                INSERT INTO placement_speaking_jobs(event_id,attempt_id,user_id,payload,status)
                VALUES (?, ?, ?, CAST(? AS JSONB), 'PROCESSING')
                ON CONFLICT DO NOTHING
                """, requestId, attemptId, userId, payload);
    }

    @Override
    @Transactional
    public void completeSent(UUID requestId, UUID attemptId, UUID userId, String failureCode, String result,
                             Instant completedAt) {
        String status = failureCode == null ? "GRADED" : "FAILED";
        int updated = jdbc.update("""
                UPDATE placement_speaking_jobs SET status=?,failure_code=?,result=CAST(? AS JSONB),completed_at=?,
                    updated_at=CURRENT_TIMESTAMP WHERE event_id=? AND status='PROCESSING'
                """, status, failureCode, result, Timestamp.from(completedAt), requestId);
        if (updated > 0) return;
        jdbc.update("""
                INSERT INTO placement_speaking_jobs(event_id,attempt_id,user_id,payload,status,failure_code,result,completed_at)
                VALUES (?, ?, ?, '{}', ?, ?, CAST(? AS JSONB), ?)
                ON CONFLICT DO NOTHING
                """, requestId, attemptId, userId, status, failureCode, result, Timestamp.from(completedAt));
    }

    @Override
    public java.util.Optional<Stored> findOwned(UUID attemptId, UUID userId) {
        return jdbc.query("SELECT status,result::text,completed_at,failure_code FROM placement_speaking_jobs "
                        + "WHERE attempt_id=? AND user_id=?",
                (rs, row) -> new Stored(rs.getString("status"), rs.getString("result"),
                        rs.getTimestamp("completed_at") == null ? null : rs.getTimestamp("completed_at").toInstant(),
                        rs.getString("failure_code")),
                attemptId, userId)
                .stream().findFirst();
    }
}
