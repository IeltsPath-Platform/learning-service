package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.study.usecase.GetTargetBandsUseCase;
import com.ieltspath.learning.infrastructure.adapter.LearningGoalRepositoryAdapter;
import com.ieltspath.learning.infrastructure.persistence.mapper.LearningGoalMapperImpl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The current target band of many learners in one read, for another service that shows it beside profiles. */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest(properties = {"spring.cloud.config.enabled=false", "spring.jpa.hibernate.ddl-auto=validate"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({LearningGoalRepositoryAdapter.class, LearningGoalMapperImpl.class, GetTargetBandsUseCase.class})
class TargetBandBatchPersistenceTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired GetTargetBandsUseCase useCase;
    @Autowired JdbcTemplate jdbc;

    @Test
    void returnsTheTargetBandOfEachLearnersActiveGoal() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        goal(first, "6.5", "ACTIVE");
        goal(second, "7.0", "ACTIVE");

        Map<UUID, BigDecimal> result = useCase.execute(Set.of(first, second));

        assertThat(result).hasSize(2);
        assertThat(result.get(first)).isEqualByComparingTo("6.5");
        assertThat(result.get(second)).isEqualByComparingTo("7.0");
    }

    @Test
    void onlyTheActiveGoalCountsAsTheCurrentTarget() {
        UUID replaced = UUID.randomUUID();
        goal(replaced, "5.5", "PAUSED");
        goal(replaced, "6.0", "ACHIEVED");
        goal(replaced, "8.0", "ACTIVE");

        assertThat(useCase.execute(Set.of(replaced)).get(replaced)).isEqualByComparingTo("8.0");
    }

    @Test
    void aLearnerWithoutAnActiveGoalIsLeftOut() {
        UUID paused = UUID.randomUUID();
        UUID abandoned = UUID.randomUUID();
        UUID none = UUID.randomUUID();
        goal(paused, "6.5", "PAUSED");
        goal(abandoned, "7.5", "ABANDONED");

        assertThat(useCase.execute(Set.of(paused, abandoned, none))).isEmpty();
    }

    @Test
    void onlyTheListedLearnersAreRead() {
        UUID listed = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        goal(listed, "6.0", "ACTIVE");
        goal(other, "9.0", "ACTIVE");

        assertThat(useCase.execute(List.of(listed))).containsOnlyKeys(listed);
    }

    @Test
    void anEmptyBatchReadsNothing() {
        assertThat(useCase.execute(Set.of())).isEmpty();
    }

    private void goal(UUID userId, String band, String status) {
        jdbc.update("INSERT INTO learning_goals (user_id, target_band, status) VALUES (?, ?, ?)",
                userId, new BigDecimal(band), status);
    }
}
