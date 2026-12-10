package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.practice.usecase.StartFreePracticeUseCase;
import com.ieltspath.learning.application.practice.usecase.SubmitPracticeAttemptUseCase;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.*;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "learning.messaging.consumer-enabled=false",
        "learning.mastery.backfill-on-startup=false", "learning.mastery.policy=MP1",
        "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class WritingObjectiveMasteryIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db").withPassword(UUID.randomUUID().toString());
    private static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase topics;
    @Autowired StartFreePracticeUseCase start;
    @Autowired SubmitPracticeAttemptUseCase submit;
    @MockitoBean LearningContentClient content;

    private final UUID user = UUID.randomUUID(), topic = UUID.randomUUID(), course = UUID.randomUUID();
    private final UUID kp = UUID.randomUUID();

    @Test
    void freeWritingChoicesAndFillsMoveMasteryWithAtMostThreePracticeAnswersAndNoOrdinaryReview() {
        when(content.getTopicSequence()).thenReturn(List.of(new Topic(topic, "WRITE", "Writing", 1, null,
                List.of(new KnowledgePoint(kp, "W_FREE", "Writing point", "PROCEDURE", "WRITING", "", true)),
                LearningSkill.WRITING, true, new Course(course, "C60", "Band 6.0", new BigDecimal("6.0"), true, true))));
        when(content.practiceSetAvailability(anyList(), anyList(), eq(3))).thenReturn(Map.of(kp, 8));
        jdbc.update("INSERT INTO topic_progress (user_id, topic_id, sequence_order) VALUES (?, ?, 1)", user, topic);
        topics.execute(user);

        submitSet(4, true);

        assertThat(evidenceCount()).isEqualTo(4);
        assertThat(profile("mastery")).isEqualTo(1.0);
        assertThat(profile("confidence")).isCloseTo(1.8, within(0.001));

        submitSet(2, false);

        assertThat(evidenceCount()).isEqualTo(6);
        assertThat(profile("mastery")).isCloseTo(1.0 / 3.0, within(0.001));
        assertThat(profile("confidence")).isCloseTo(1.8, within(0.001));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id = ? AND correct = false",
                Integer.class, user)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id = ?", Integer.class, user))
                .isZero();
    }

    private void submitSet(int size, boolean correct) {
        UUID packageId = UUID.randomUUID(), version = UUID.randomUUID();
        List<Item> items = IntStream.range(0, size).mapToObj(index -> new Item(UUID.randomUUID(), index,
                "Choose or fill", List.of(new Option("A", "Correct", 1), new Option("B", "Wrong", 2)),
                index % 2 == 0 ? Map.<String, Object>of("type", "CHOICE", "correct", "A")
                        : Map.<String, Object>of("type", "FILL", "accepted", List.of("A")),
                "Explanation", BigDecimal.ONE, List.of(new KnowledgePointMapping(kp, BigDecimal.ONE)))).toList();
        when(content.searchPracticeSets(eq(kp), anyList(), eq(3), anyInt()))
                .thenReturn(List.of(new PracticeSet(packageId, version, "P_FREE", size, size)));
        when(content.getPackageVersion(version)).thenReturn(new PackageVersion(version, packageId, "PRACTICE_SET",
                null, Map.of(), List.of(new Section(UUID.randomUUID(), "Practice", "WRITING", null, 1, null, items))));
        start.execute(user, kp);
        UUID attempt = jdbc.queryForObject("SELECT id FROM practice_attempts WHERE user_id = ? AND package_id = ?",
                UUID.class, user, packageId);
        var command = new SubmitExerciseCommand(UUID.randomUUID(), items.stream().map(item ->
                new SubmitExerciseCommand.Answer(item.questionVersionId(), correct ? "A" : "B")).toList());

        var result = submit.execute(user, attempt, command);

        assertThat(result.correct()).isEqualTo(correct ? size : 0);
        assertThat(result.countedAsEvidence()).isTrue();
        submit.execute(user, attempt, command);
    }

    private int evidenceCount() {
        return jdbc.queryForObject("SELECT count(*) FROM kp_evidence WHERE user_id = ? AND kp_id = ? "
                + "AND source = 'free_practice'", Integer.class, user, kp);
    }

    private double profile(String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM kp_mastery_profiles WHERE user_id = ? "
                + "AND knowledge_point_id = ?", Double.class, user, kp);
    }
}
