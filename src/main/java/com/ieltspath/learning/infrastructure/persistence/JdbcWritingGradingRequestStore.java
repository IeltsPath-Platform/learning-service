package com.ieltspath.learning.infrastructure.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import com.ieltspath.learning.application.writing.port.WritingGradingRequestStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcWritingGradingRequestStore implements WritingGradingRequestStore {
    private static final String COLUMNS = "id, submission_id, user_id, quota_day, sent_at, finished_at";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcWritingGradingRequestStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void send(WritingGradingRequestedV1 event, LocalDate quotaDay, Instant now) {
        jdbc.update("""
                INSERT INTO writing_grading_requests (id, submission_id, user_id, quota_day, sent_at, last_sent_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, event.eventId(), event.data().subjectId(), event.data().userId(), quotaDay, Timestamp.from(now),
                Timestamp.from(now));
        jdbc.update("UPDATE lesson_writing_submissions SET grading_request_id = ? WHERE id = ?", event.eventId(),
                event.data().subjectId());
        publish(event, now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void sendAgain(WritingGradingRequestedV1 event, Instant now) {
        jdbc.update("UPDATE writing_grading_requests SET last_sent_at = ? WHERE id = ?", Timestamp.from(now),
                event.eventId());
        publish(event, now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Request> lock(UUID requestId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM writing_grading_requests WHERE id = ? FOR UPDATE",
                JdbcWritingGradingRequestStore::request, requestId).stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Request> lockUnanswered(Instant lastSentBefore) {
        return jdbc.query("SELECT " + COLUMNS + " FROM writing_grading_requests WHERE finished_at IS NULL "
                        + "AND last_sent_at < ? ORDER BY last_sent_at, id LIMIT 1 FOR UPDATE SKIP LOCKED",
                JdbcWritingGradingRequestStore::request, Timestamp.from(lastSentBefore)).stream().findFirst();
    }

    @Override
    public List<UUID> findUnanswered(Instant sentBefore, int limit) {
        return jdbc.query("SELECT id FROM writing_grading_requests WHERE finished_at IS NULL AND sent_at < ? "
                + "ORDER BY sent_at, id LIMIT ?", (row, index) -> row.getObject("id", UUID.class),
                Timestamp.from(sentBefore), limit);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void finish(UUID requestId, String outcome, Instant now) {
        jdbc.update("UPDATE writing_grading_requests SET finished_at = ?, outcome = ? WHERE id = ? AND finished_at IS NULL",
                Timestamp.from(now), outcome, requestId);
    }

    /** The row has its own id: the same event may be sent more than once. The request id follows it through both services. */
    private void publish(WritingGradingRequestedV1 event, Instant now) {
        try {
            jdbc.update("""
                    INSERT INTO placement_speaking_outbox (id, event_type, payload, correlation_id, created_at)
                    VALUES (?, ?, CAST(? AS JSONB), ?, ?)
                    """, UUID.randomUUID(), event.eventType(), json.writeValueAsString(event),
                    event.eventId().toString(), Timestamp.from(now));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Writing grading request could not be serialized", exception);
        }
    }

    private static Request request(ResultSet row, int index) throws SQLException {
        return new Request(row.getObject("id", UUID.class), row.getObject("submission_id", UUID.class),
                row.getObject("user_id", UUID.class), row.getObject("quota_day", LocalDate.class),
                row.getTimestamp("sent_at").toInstant(), row.getTimestamp("finished_at") != null);
    }
}