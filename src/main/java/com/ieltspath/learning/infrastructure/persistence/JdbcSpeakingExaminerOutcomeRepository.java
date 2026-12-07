package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.speaking.repository.SpeakingExaminerOutcomeRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcSpeakingExaminerOutcomeRepository implements SpeakingExaminerOutcomeRepository {
    private final JdbcTemplate jdbc;

    public JdbcSpeakingExaminerOutcomeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(UUID submissionId, UUID userId, UUID reviewSubmissionId, BigDecimal overallBand,
                                  String signalsJson) {
        return jdbc.update("""
                INSERT INTO speaking_examiner_outcomes (submission_id, user_id, review_submission_id, overall_band, signals)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb))
                ON CONFLICT DO NOTHING
                """, submissionId, userId, reviewSubmissionId, overallBand, signalsJson) == 1;
    }

    @Override
    public Optional<Outcome> find(UUID submissionId) {
        return jdbc.query("SELECT overall_band, signals::text FROM speaking_examiner_outcomes WHERE submission_id = ?",
                (row, index) -> new Outcome(row.getBigDecimal(1), row.getString(2)), submissionId).stream().findFirst();
    }
}
