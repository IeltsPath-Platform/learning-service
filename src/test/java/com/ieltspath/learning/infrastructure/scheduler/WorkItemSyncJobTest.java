package com.ieltspath.learning.infrastructure.scheduler;

import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.FlagKind;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.FlagStatus;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.LearnerFlag;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
class WorkItemSyncJobTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db").withPassword(UUID.randomUUID().toString());

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.auth.internal-jwt-secret", () -> "dGVzdC1vbmx5LWludGVybmFsLWp3dC1zaWduaW5nLWtleQ==");
    }

    @Autowired WorkItemSyncJob job;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired com.ieltspath.learning.application.staff.service.WorkItemSync sync;
    @MockitoBean StaffInsightRepository insight;

    @BeforeEach
    void setupSources() {
        when(insight.openRemediation()).thenReturn(List.of());
        when(insight.openFlags()).thenReturn(List.of());
        when(insight.addWorkItem(any(), any(), any(), any(), any())).thenReturn(true);
    }

    private static LearnerFlag flag(UUID flagId, UUID userId) {
        return new LearnerFlag(flagId, userId, FlagKind.BURST_SUBMISSIONS, "{}", FlagStatus.OPEN, null, null,
                java.time.Instant.now(), null);
    }

    @Test
    void doesNotHoldTheAdvisoryLockWhileReadingTheSources() throws Exception {
        CountDownLatch readStarted = new CountDownLatch(1);
        CountDownLatch releaseRead = new CountDownLatch(1);
        doAnswer(invocation -> {
            readStarted.countDown();
            assertTrue(releaseRead.await(10, TimeUnit.SECONDS), "the test releases the read");
            return List.of();
        }).when(insight).openFlags();

        CompletableFuture<Integer> run = CompletableFuture.supplyAsync(job::runOnce);
        try {
            assertTrue(readStarted.await(10, TimeUnit.SECONDS), "work item sync reached the sources");
            assertTrue(canAcquireWorkItemSyncLock(), "another instance can acquire the lock while the read is pending");
        } finally {
            releaseRead.countDown();
        }
        run.get(10, TimeUnit.SECONDS);
    }

    @Test
    void appliesOnlyOneRoundWhenTwoInstancesRace() throws Exception {
        UUID flagId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Set<UUID> inserted = ConcurrentHashMap.newKeySet();
        when(insight.openFlags()).thenReturn(List.of(flag(flagId, userId)));
        when(insight.addWorkItem(Queue.EXAMINER, WorkKind.LEARNER_FLAG, userId, flagId,
                "{\"kind\":\"BURST_SUBMISSIONS\"}")).thenAnswer(invocation -> inserted.add(invocation.getArgument(3)));
        WorkItemSyncJob secondInstance = new WorkItemSyncJob(sync, jdbc, transactionManager, true);

        CompletableFuture<Integer> first = CompletableFuture.supplyAsync(job::runOnce);
        CompletableFuture<Integer> second = CompletableFuture.supplyAsync(secondInstance::runOnce);
        int totalAdded = Math.max(0, first.get(10, TimeUnit.SECONDS)) + Math.max(0, second.get(10, TimeUnit.SECONDS));

        assertEquals(1, totalAdded);
        assertEquals(1, inserted.size());
    }

    private boolean canAcquireWorkItemSyncLock() throws Exception {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT pg_try_advisory_lock(hashtext('learning:work-item-sync'))")) {
            try (var result = statement.executeQuery()) {
                result.next();
                boolean acquired = result.getBoolean(1);
                if (acquired) {
                    try (var unlock = connection.createStatement()) {
                        unlock.execute("SELECT pg_advisory_unlock(hashtext('learning:work-item-sync'))");
                    }
                }
                return acquired;
            }
        }
    }
}
