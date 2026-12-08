package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.mockexam.entity.MockExamStart;
import com.ieltspath.learning.domain.mockexam.repository.MockExamStartRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcMockExamStartRepository implements MockExamStartRepository {
    private final JdbcTemplate jdbc;

    public JdbcMockExamStartRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<MockExamStart> findByRequestId(UUID requestId) {
        return jdbc.query("SELECT * FROM mock_exam_starts WHERE request_id = ?", (row, index) -> map(row), requestId)
                .stream().findFirst();
    }

    @Override
    public Optional<MockExamStart> findByAttemptId(UUID attemptId) {
        return jdbc.query("SELECT * FROM mock_exam_starts WHERE attempt_id = ?", (row, index) -> map(row), attemptId)
                .stream().findFirst();
    }

    @Override
    public List<MockExamStart> findPending(UUID userId) {
        return jdbc.query("SELECT * FROM mock_exam_starts WHERE user_id = ? AND status = 'PENDING' "
                + "ORDER BY created_at, id", (row, index) -> map(row), userId);
    }

    @Override
    public MockExamStart createPending(UUID userId, UUID packageVersionId, int pointCost, UUID requestId) {
        jdbc.update("INSERT INTO mock_exam_starts (user_id, package_version_id, point_cost, request_id, status) "
                + "VALUES (?, ?, ?, ?, 'PENDING')", userId, packageVersionId, pointCost, requestId);
        return findByRequestId(requestId).orElseThrow();
    }

    @Override
    public void recordPayment(UUID requestId, UUID ledgerEntryId) {
        jdbc.update("UPDATE mock_exam_starts SET ledger_entry_id = ? WHERE request_id = ? AND status = 'PENDING'",
                ledgerEntryId, requestId);
    }

    @Override
    public void markStarted(UUID requestId, UUID attemptId) {
        jdbc.update("UPDATE mock_exam_starts SET status = 'STARTED', attempt_id = ?, settled_at = clock_timestamp() "
                + "WHERE request_id = ? AND status = 'PENDING'", attemptId, requestId);
    }

    @Override
    public boolean cancel(UUID requestId) {
        return jdbc.update("UPDATE mock_exam_starts SET status = 'CANCELLED', settled_at = clock_timestamp() "
                + "WHERE request_id = ? AND status = 'PENDING'", requestId) > 0;
    }

    private static MockExamStart map(ResultSet row) throws SQLException {
        return new MockExamStart(row.getObject("id", UUID.class), row.getObject("user_id", UUID.class),
                row.getObject("package_version_id", UUID.class), row.getInt("point_cost"),
                row.getObject("request_id", UUID.class), MockExamStart.Status.valueOf(row.getString("status")),
                row.getObject("ledger_entry_id", UUID.class), row.getObject("attempt_id", UUID.class));
    }
}