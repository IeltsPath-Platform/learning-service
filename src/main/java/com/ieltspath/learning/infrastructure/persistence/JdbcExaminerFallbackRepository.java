package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcExaminerFallbackRepository implements ExaminerFallbackRepository {
    private final JdbcTemplate jdbc;
    public JdbcExaminerFallbackRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    @Override public Optional<Send> find(UUID id) {
        return jdbc.query("SELECT submission_id,user_id,skill,sent_day,original_point_cost FROM examiner_fallback_sends WHERE submission_id=?",
                (rs, row) -> new Send(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getObject(4, LocalDate.class), rs.getInt(5)), id).stream().findFirst();
    }
    @Override public int count(UUID user, LocalDate day) {
        return jdbc.queryForObject("SELECT count(*) FROM examiner_fallback_sends WHERE user_id=? AND sent_day=?", Integer.class, user, day);
    }
    @Override public void insert(Send send) {
        jdbc.update("INSERT INTO examiner_fallback_sends (submission_id,user_id,skill,sent_day,original_point_cost) VALUES (?,?,?,?,?)",
                send.submissionId(), send.userId(), send.skill(), send.day(), send.originalPointCost());
    }
    @Override public void delete(UUID id) { jdbc.update("DELETE FROM examiner_fallback_sends WHERE submission_id=?", id); }
    @Override public java.util.Set<UUID> pendingDispatch(java.util.Collection<UUID> ids) {
        if (ids.isEmpty()) return java.util.Set.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        return new java.util.HashSet<>(jdbc.query("SELECT f.submission_id FROM examiner_fallback_sends f WHERE f.submission_id IN ("
                + placeholders + ") AND NOT EXISTS (SELECT 1 FROM human_review_requests r WHERE r.submission_id=f.submission_id) "
                + "AND NOT EXISTS (SELECT 1 FROM speaking_human_review_requests r WHERE r.submission_id=f.submission_id)",
                (rs, row) -> rs.getObject(1, UUID.class), ids.toArray()));
    }
}
