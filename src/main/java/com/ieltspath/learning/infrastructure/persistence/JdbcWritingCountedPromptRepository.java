package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.writing.repository.WritingCountedPromptRepository;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcWritingCountedPromptRepository implements WritingCountedPromptRepository {
    private final JdbcTemplate jdbc;

    public JdbcWritingCountedPromptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One statement: the row is inserted when the prompt is free, and the conflict branch only matches (and so only
     * returns a row) when the same essay already holds the prompt, which makes a repeated claim a no-op that still
     * answers true.
     */
    @Override
    public boolean claim(UUID userId, UUID questionId, CountedPrompt.Source source, UUID submissionRef,
                         Instant countedAt) {
        return !jdbc.queryForList("""
                INSERT INTO writing_counted_prompts (user_id, question_id, source, submission_ref, counted_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (user_id, question_id) DO UPDATE SET counted_at = writing_counted_prompts.counted_at
                WHERE writing_counted_prompts.submission_ref = EXCLUDED.submission_ref
                RETURNING question_id
                """, UUID.class, userId, questionId, source.name(), submissionRef, Timestamp.from(countedAt)).isEmpty();
    }

    @Override
    public Optional<CountedPrompt> find(UUID userId, UUID questionId) {
        return jdbc.query("""
                SELECT question_id, source, submission_ref, counted_at FROM writing_counted_prompts
                WHERE user_id = ? AND question_id = ?
                """, (row, index) -> new CountedPrompt(row.getObject("question_id", UUID.class),
                CountedPrompt.Source.valueOf(row.getString("source")), row.getObject("submission_ref", UUID.class),
                row.getTimestamp("counted_at").toInstant()), userId, questionId).stream().findFirst();
    }

    @Override
    public boolean release(UUID userId, UUID submissionRef) {
        return jdbc.update("DELETE FROM writing_counted_prompts WHERE user_id = ? AND submission_ref = ?",
                userId, submissionRef) > 0;
    }
}
