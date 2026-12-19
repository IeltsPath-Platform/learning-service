package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.study.vo.ActivityCounts;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The answer history the demo-data callback writes, read back through the administrator's activity queries. */
@Testcontainers(disabledWithoutDocker = true)
class DemoDataCallbackTest {
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    @Container
    final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void connect() {
        dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void activityScreenHasDailyCountsAndRetention() {
        migrate(false);
        assertEquals(0, count("SELECT count(*) FROM question_attempt_events"));

        migrate(true);
        assertEquals(40, count("SELECT count(DISTINCT user_id) FROM question_attempt_events"));
        assertEquals(0, count("SELECT count(*) FROM question_attempt_events WHERE occurred_at > now()"));

        Instant today = LocalDate.now(VIETNAM).atStartOfDay(VIETNAM).toInstant();
        JdbcActivityRepository activity = new JdbcActivityRepository(jdbc);
        List<ActivityCounts.Daily> days = activity.daily(today.minus(Duration.ofDays(30)), today.minus(Duration.ofDays(1)));
        assertEquals(30, days.size());
        assertTrue(days.stream().filter(day -> day.dau() > 0).count() >= 25, days::toString);
        assertTrue(days.stream().allMatch(day -> day.wau() > 0 && day.dau() <= day.wau() && day.wau() <= day.mau()), days::toString);

        List<ActivityCounts.Cohort> cohorts = activity.cohorts(today.minus(Duration.ofDays(100)), today.plus(Duration.ofDays(1)));
        assertTrue(cohorts.size() >= 8, cohorts::toString);
        assertEquals(40, cohorts.stream().mapToLong(ActivityCounts.Cohort::size).sum());
        assertTrue(cohorts.stream().anyMatch(cohort -> cohort.week8() > 0), cohorts::toString);
        assertTrue(cohorts.stream().anyMatch(cohort -> cohort.week1() < cohort.size()), cohorts::toString);
    }

    @Test
    void aLaterRunOnlyAddsTheDaysSinceTheLastOne() {
        migrate(true);
        long rows = count("SELECT count(*) FROM question_attempt_events");
        migrate(true);
        // A minute may have passed between the runs, so at most one more question per learner became due.
        assertTrue(count("SELECT count(*) FROM question_attempt_events") - rows <= 40);

        // As if the first run had been three days ago: the learners keep their first day.
        jdbc.update("DELETE FROM question_attempt_events WHERE occurred_at > now() - interval '3 days'");
        String firstDays = "SELECT md5(string_agg(first_day::text, ',' ORDER BY user_id)) FROM "
                + "(SELECT user_id, min(occurred_at) AS first_day FROM question_attempt_events GROUP BY user_id) firsts";
        String before = jdbc.queryForObject(firstDays, String.class);
        migrate(true);
        assertEquals(before, jdbc.queryForObject(firstDays, String.class));
        assertTrue(Math.abs(count("SELECT count(*) FROM question_attempt_events") - rows) <= 40);
    }

    private void migrate(boolean demoData) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration", "classpath:db/callback").outOfOrder(true)
                .placeholders(Map.of("demoData", String.valueOf(demoData))).load().migrate();
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
