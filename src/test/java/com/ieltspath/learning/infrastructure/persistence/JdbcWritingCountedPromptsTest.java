package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The table of counted writing prompts: one essay per learner and prompt, claimed once, freed by its own reference. */
@Testcontainers(disabledWithoutDocker = true)
class JdbcWritingCountedPromptsTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z").truncatedTo(ChronoUnit.MILLIS);

    private static JdbcTemplate jdbc;
    private static JdbcWritingCountedPromptRepository repository;

    private final UUID user = UUID.randomUUID();
    private final UUID question = UUID.randomUUID();

    @BeforeAll
    static void migrate() {
        var source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(source);
        repository = new JdbcWritingCountedPromptRepository(jdbc);
    }

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE writing_counted_prompts");
    }

    @Test
    void thePrimaryKeyAllowsOnlyOneRowPerLearnerAndPrompt() {
        insertRow(user, question, UUID.randomUUID());

        assertThatThrownBy(() -> insertRow(user, question, UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
        insertRow(UUID.randomUUID(), question, UUID.randomUUID());
        insertRow(user, UUID.randomUUID(), UUID.randomUUID());
    }

    @Test
    void claimingAFreePromptHoldsItForTheEssay() {
        UUID essay = UUID.randomUUID();

        assertThat(repository.claim(user, question, CountedPrompt.Source.LESSON, essay, NOW)).isTrue();

        CountedPrompt held = repository.find(user, question).orElseThrow();
        assertThat(held.submissionRef()).isEqualTo(essay);
        assertThat(held.source()).isEqualTo(CountedPrompt.Source.LESSON);
        assertThat(held.questionId()).isEqualTo(question);
        assertThat(held.countedAt()).isEqualTo(NOW);
    }

    @Test
    void claimingAgainByTheSameEssayIsIdempotent() {
        UUID essay = UUID.randomUUID();
        repository.claim(user, question, CountedPrompt.Source.LESSON, essay, NOW);

        assertThat(repository.claim(user, question, CountedPrompt.Source.LESSON, essay, NOW.plusSeconds(60))).isTrue();

        assertThat(count()).isEqualTo(1);
        assertThat(repository.find(user, question).orElseThrow().countedAt()).as("the first claim is kept").isEqualTo(NOW);
    }

    @Test
    void anotherEssayCannotTakeAHeldPrompt() {
        UUID first = UUID.randomUUID();
        repository.claim(user, question, CountedPrompt.Source.LESSON, first, NOW);

        assertThat(repository.claim(user, question, CountedPrompt.Source.PRACTICE, UUID.randomUUID(), NOW)).isFalse();

        CountedPrompt held = repository.find(user, question).orElseThrow();
        assertThat(held.submissionRef()).isEqualTo(first);
        assertThat(held.source()).isEqualTo(CountedPrompt.Source.LESSON);
    }

    @Test
    void releasingFreesOnlyThePromptsThatEssayHeldAndLetsAnotherEssayCount() {
        UUID first = UUID.randomUUID(), other = UUID.randomUUID();
        UUID otherQuestion = UUID.randomUUID();
        repository.claim(user, question, CountedPrompt.Source.LESSON, first, NOW);
        repository.claim(user, otherQuestion, CountedPrompt.Source.LESSON, other, NOW);

        assertThat(repository.release(user, first)).isTrue();
        assertThat(repository.release(user, first)).as("nothing left to free").isFalse();

        assertThat(repository.find(user, question)).isEmpty();
        assertThat(repository.find(user, otherQuestion)).isPresent();
        UUID next = UUID.randomUUID();
        assertThat(repository.claim(user, question, CountedPrompt.Source.PRACTICE, next, NOW)).isTrue();
    }

    @Test
    void releasingNeverTouchesAnotherLearnersRows() {
        UUID essay = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        repository.claim(stranger, question, CountedPrompt.Source.LESSON, essay, NOW);

        assertThat(repository.release(user, essay)).isFalse();

        assertThat(repository.find(stranger, question)).isPresent();
    }

    private void insertRow(UUID learner, UUID prompt, UUID ref) {
        jdbc.update("INSERT INTO writing_counted_prompts (user_id, question_id, source, submission_ref) "
                + "VALUES (?, ?, 'LESSON', ?)", learner, prompt, ref);
    }

    private int count() {
        return jdbc.queryForObject("SELECT count(*) FROM writing_counted_prompts", Integer.class);
    }
}
