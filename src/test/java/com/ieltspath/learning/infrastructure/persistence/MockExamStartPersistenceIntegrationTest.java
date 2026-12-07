package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.domain.mockexam.entity.MockExamStart;
import com.ieltspath.learning.domain.mockexam.repository.MockExamStartRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {"spring.config.import=", "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false", "spring.jpa.hibernate.ddl-auto=validate",
        "management.health.rabbit.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"})
@Testcontainers(disabledWithoutDocker = true)
class MockExamStartPersistenceIntegrationTest {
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
    @Autowired MockExamStartRepository starts;
    @MockitoBean AccessClient access;

    private final UUID user = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();

    @BeforeEach
    void clear() {
        jdbc.update("DELETE FROM mock_exam_starts");
    }

    @Test
    void aStartMovesFromPendingToStartedWithItsFeeAndAttempt() {
        UUID request = UUID.randomUUID();
        var pending = starts.createPending(user, version, 12, request);
        assertThat(pending.status()).isEqualTo(MockExamStart.Status.PENDING);
        assertThat(starts.findPending(user)).extracting(MockExamStart::requestId).containsExactly(request);

        UUID ledger = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        starts.recordPayment(request, ledger);
        starts.markStarted(request, attempt);

        var started = starts.findByRequestId(request).orElseThrow();
        assertThat(started.status()).isEqualTo(MockExamStart.Status.STARTED);
        assertThat(started.ledgerEntryId()).isEqualTo(ledger);
        assertThat(started.attemptId()).isEqualTo(attempt);
        assertThat(starts.findPending(user)).isEmpty();
    }

    @Test
    void cancellingOnlyEndsAStartThatIsStillPending() {
        UUID request = UUID.randomUUID();
        starts.createPending(user, version, 12, request);

        assertThat(starts.cancel(request)).isTrue();
        assertThat(starts.cancel(request)).isFalse();

        starts.markStarted(request, UUID.randomUUID());
        assertThat(starts.findByRequestId(request).orElseThrow().status()).isEqualTo(MockExamStart.Status.CANCELLED);
    }

    @Test
    void aRequestIdCanOnlyBeUsedOnce() {
        UUID request = UUID.randomUUID();
        starts.createPending(user, version, 12, request);

        assertThatThrownBy(() -> starts.createPending(UUID.randomUUID(), version, 0, request))
                .isInstanceOf(DuplicateKeyException.class);
    }
}