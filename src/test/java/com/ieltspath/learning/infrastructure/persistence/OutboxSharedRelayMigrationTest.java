package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.commonoutbox.JdbcOutboxStore;
import com.ieltspath.commonoutbox.OutboxRecord;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The columns the shared relay needs are added; events still waiting are delivered and published ones stay published. */
@Testcontainers(disabledWithoutDocker = true)
class OutboxSharedRelayMigrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    @Test
    void waitingEventsAreStillClaimedAndPublishedOnesAreNot() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("74").load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        UUID waiting = row(jdbc, false);
        UUID published = row(jdbc, true);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        List<OutboxRecord> claimed = new JdbcOutboxStore(jdbc, "placement_speaking_outbox")
                .claim(10, Duration.ofSeconds(60));
        assertThat(claimed).extracting(OutboxRecord::id).containsExactly(waiting).doesNotContain(published);
        assertThat(claimed.get(0).createdAt()).isBefore(Instant.now().plusSeconds(1));
    }

    private static UUID row(JdbcTemplate jdbc, boolean published) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO placement_speaking_outbox (id, event_type, payload, published_at) "
                + "VALUES (?, 'SpeakingGradingCompleted.v1', '{}'::jsonb, " + (published ? "now()" : "NULL") + ")", id);
        return id;
    }
}
