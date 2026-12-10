package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import java.time.Instant;
import java.time.LocalDate;
import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcExaminerFallbackRepository implements ExaminerFallbackRepository {
    private static final String SELECT = "SELECT submission_id,user_id,skill,sent_day,original_point_cost,generation,"
            + "ledger_entry_id,review_submission_id,closed_at,released,completed_at FROM examiner_fallback_sends ";
    private static final RowMapper<Send> ROW = (rs, row) -> new Send(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
            rs.getString(3), rs.getObject(4, LocalDate.class), rs.getInt(5), rs.getInt(6), rs.getObject(7, UUID.class),
            rs.getObject(8, UUID.class), rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant(), rs.getBoolean(10),
            rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant());
    private final JdbcTemplate jdbc;

    public JdbcExaminerFallbackRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Optional<Send> find(UUID id) {
        return jdbc.query(SELECT + "WHERE submission_id=? ORDER BY generation DESC LIMIT 1", ROW, id).stream().findFirst();
    }
    @Override public Optional<Send> findByReview(UUID user, UUID review) {
        return jdbc.query(SELECT + "WHERE user_id=? AND review_submission_id=?", ROW, user, review).stream().findFirst();
    }
    @Override public boolean hasEarlierAcceptedSend(UUID id, int generation) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM examiner_fallback_sends "
                + "WHERE submission_id=? AND generation<? AND NOT released)", Boolean.class, id, generation));
    }
    @Override public int count(UUID user, LocalDate day) {
        return jdbc.queryForObject("SELECT count(*) FROM examiner_fallback_sends WHERE user_id=? AND sent_day=? AND NOT released",
                Integer.class, user, day);
    }
    @Override public void insert(Send send) {
        jdbc.update("INSERT INTO examiner_fallback_sends (submission_id,user_id,skill,sent_day,original_point_cost,generation) VALUES (?,?,?,?,?,?)",
                send.submissionId(), send.userId(), send.skill(), send.day(), send.originalPointCost(), send.generation());
    }
    /** A refused dispatch frees quota but keeps its debit generation so a refunded debit cannot be reused. */
    @Override public void release(UUID id, int generation) {
        jdbc.update("UPDATE examiner_fallback_sends SET released=true,closed_at=CURRENT_TIMESTAMP "
                + "WHERE submission_id=? AND generation=? AND closed_at IS NULL", id, generation);
    }
    @Override public void recordLedger(UUID id, int generation, UUID ledger) {
        jdbc.update("UPDATE examiner_fallback_sends SET ledger_entry_id=COALESCE(ledger_entry_id,?) WHERE submission_id=? AND generation=?",
                ledger, id, generation);
    }
    @Override public void recordReview(UUID id, int generation, UUID review) {
        jdbc.update("UPDATE examiner_fallback_sends SET review_submission_id=COALESCE(review_submission_id,?) WHERE submission_id=? AND generation=?",
                review, id, generation);
    }
    @Override public void close(UUID id, int generation, Instant at) {
        jdbc.update("UPDATE examiner_fallback_sends SET closed_at=COALESCE(closed_at,?) WHERE submission_id=? AND generation=?",
                Timestamp.from(at), id, generation);
    }
    @Override public void complete(UUID id, int generation, Instant at) {
        jdbc.update("UPDATE examiner_fallback_sends SET completed_at=COALESCE(completed_at,?) WHERE submission_id=? AND generation=? AND closed_at IS NULL",
                Timestamp.from(at), id, generation);
    }
    @Override public java.util.Set<UUID> pendingDispatch(java.util.Collection<UUID> ids) {
        if (ids.isEmpty()) return java.util.Set.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        return new java.util.HashSet<>(jdbc.query("SELECT f.submission_id FROM examiner_fallback_sends f WHERE f.closed_at IS NULL AND f.submission_id IN ("
                + placeholders + ") AND NOT EXISTS (SELECT 1 FROM human_review_requests r WHERE r.submission_id=f.submission_id) "
                + "AND NOT EXISTS (SELECT 1 FROM speaking_human_review_requests r WHERE r.submission_id=f.submission_id)",
                (rs, row) -> rs.getObject(1, UUID.class), ids.toArray()));
    }
}
