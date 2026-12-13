package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.assessment.command.AssessmentResult;
import com.ieltspath.learning.application.assessment.usecase.ApplyAssessmentResultUseCase;
import com.ieltspath.learning.application.assessment.usecase.ReleasePlacementAssignmentUseCase;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.study.command.ChangeLearningGoalStatusCommand;
import com.ieltspath.learning.application.study.command.CreateLearningGoalCommand;
import com.ieltspath.learning.application.study.port.StudySourceVerifier;
import com.ieltspath.learning.application.study.port.StudyTimezones;
import com.ieltspath.learning.application.study.usecase.ChangeLearningGoalStatusUseCase;
import com.ieltspath.learning.application.study.usecase.CreateLearningGoalUseCase;
import com.ieltspath.learning.application.study.usecase.StartStudySessionUseCase;
import com.ieltspath.learning.domain.assessment.aggregate.PlacementAssignment;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.assessment.repository.PlacementAssignmentRepository;
import com.ieltspath.learning.domain.assessment.vo.PlacementPool;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Use cases that need another service, with the real clients behind {@code RemoteCallGuard} in FAIL mode: a call made
 * while a transaction is open raises an {@link AssertionError} here. No service is running, so a call made correctly
 * ends in the client's own fallback or error.
 */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "learning.messaging.consumer-enabled=false",
        "learning.mastery.backfill-on-startup=false", "learning.league.close-enabled=false",
        "app.auth.internal-jwt-issuer=urn:code-base:api-gateway", "learning.remote-call-guard=FAIL",
        "learning.assessment.base-url=http://127.0.0.1:1"
})
@Testcontainers(disabledWithoutDocker = true)
class RemoteReadBoundaryIntegrationTest {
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

    @Autowired CreateLearningGoalUseCase createGoal;
    @Autowired ChangeLearningGoalStatusUseCase changeGoal;
    @Autowired StartStudySessionUseCase startSession;
    @Autowired ReleasePlacementAssignmentUseCase release;
    @Autowired ApplyAssessmentResultUseCase applyResult;
    @Autowired PlacementAssignmentRepository assignments;
    @Autowired LearnerPlacementRepository placements;
    @Autowired StudyTimezones timezones;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean StudySourceVerifier verifier;

    @Test
    void theGuardIsOnForTheTimezoneClient() {
        assertThrows(AssertionError.class, () -> new TransactionTemplate(transactions)
                .execute(status -> timezones.zoneOf(UUID.randomUUID())));
    }

    @Test
    void goalsAndStudySessionsReadTheTimezoneOutsideTheirTransactions() {
        UUID user = UUID.randomUUID();
        var first = createGoal.execute(new CreateLearningGoalCommand(user, new BigDecimal("6.5"), null, 30));
        createGoal.execute(new CreateLearningGoalCommand(user, new BigDecimal("7.0"), null, 45));
        assertEquals("ACTIVE",
                changeGoal.execute(new ChangeLearningGoalStatusCommand(first.id(), user, "ACTIVE")).status());

        UUID source = UUID.randomUUID();
        when(verifier.verify(any(), any(), any())).thenReturn(new StudySourceVerifier.Context(source, null));
        assertEquals("OPEN", startSession.execute(user, UUID.randomUUID(), "LESSON", source, false).status());
    }

    @Test
    void releasingAsksAssessmentOutsideTheTransactionAndKeepsTheAssignmentWhenItCannot() {
        UUID user = UUID.randomUUID();
        var assignment = PlacementAssignment.assign(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                PlacementPool.BAND_3_5, Instant.now());
        assignments.save(assignment);

        var error = assertThrows(LearningRequestException.class, () -> release.execute(user, assignment.id()));

        assertEquals(503, error.getStatus());
        assertTrue(assignments.findOpen(user).isPresent());
    }

    @Test
    void anOlderAttemptGradedLaterDoesNotReplaceTheStoredBand() {
        UUID user = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        applyResult.execute(placement(user, "6.5", now.minusSeconds(100), now.minusSeconds(90), false));
        applyResult.execute(placement(user, "3.0", now.minusSeconds(50), now.minusSeconds(40), true));
        assertEquals(0, new BigDecimal("6.5").compareTo(placements.find(user).orElseThrow().band().value()));

        applyResult.execute(placement(user, "4.0", now.minusSeconds(500), now, false));

        var stored = placements.find(user).orElseThrow();
        assertEquals(0, new BigDecimal("6.5").compareTo(stored.band().value()));
        assertEquals(now.minusSeconds(100), stored.submittedAt());
    }

    private static AssessmentResult placement(UUID user, String band, Instant submitted, Instant completed,
                                              boolean partial) {
        return new AssessmentResult(UUID.randomUUID(), user, null, UUID.randomUUID(), UUID.randomUUID(), 1,
                "PLACEMENT", completed, List.of(), new BigDecimal(band), partial, submitted);
    }
}
