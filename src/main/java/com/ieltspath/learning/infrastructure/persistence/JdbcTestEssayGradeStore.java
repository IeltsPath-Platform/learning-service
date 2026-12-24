package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.writing.port.TestEssayGradeStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcTestEssayGradeStore implements TestEssayGradeStore {
    private final JdbcTemplate jdbc;

    public JdbcTestEssayGradeStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void add(SentEssay essay) {
        jdbc.update("""
                INSERT INTO test_essay_grades (request_id, attempt_id, attempt_item_id, user_id, question_version_id, stem,
                                               task, pass_band, essay_text)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, essay.requestId(), essay.attemptId(), essay.attemptItemId(), essay.userId(), essay.questionVersionId(),
                essay.stem(), essay.task(), essay.passBand(), essay.essayText());
    }

    @Override
    public Optional<SentEssay> find(UUID requestId) {
        return jdbc.query("""
                SELECT request_id, attempt_id, attempt_item_id, user_id, question_version_id, stem, task, pass_band,
                       essay_text
                FROM test_essay_grades WHERE request_id = ?
                """, (row, index) -> new SentEssay(row.getObject("request_id", UUID.class),
                row.getObject("attempt_id", UUID.class), row.getObject("attempt_item_id", UUID.class),
                row.getObject("user_id", UUID.class), row.getObject("question_version_id", UUID.class),
                row.getString("stem"), row.getString("task"), row.getBigDecimal("pass_band"),
                row.getString("essay_text")), requestId).stream().findFirst();
    }

    @Override
    public boolean complete(UUID requestId, String failureCode, String result, Instant completedAt) {
        return jdbc.update("""
                UPDATE test_essay_grades SET status = ?, failure_code = ?, result = CAST(? AS JSONB), completed_at = ?
                WHERE request_id = ? AND status = 'PROCESSING'
                """, failureCode == null ? "GRADED" : "FAILED", failureCode, result, Timestamp.from(completedAt),
                requestId) == 1;
    }
}
