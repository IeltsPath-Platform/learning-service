package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.assessment.result.TestGradesResult;
import com.ieltspath.learning.application.assessment.usecase.GetTestGradesUseCase;
import com.ieltspath.learning.domain.shared.repository.DeletedUserRepository;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Learning's copy of the test Speaking grading-service grades, through a real RabbitMQ and the real consumer. */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "learning.mastery.backfill-on-startup=false",
        "learning.league.close-enabled=false", "learning.rewards.relay-enabled=false",
        "learning.grading-service.max-delivery-attempts=1", "app.outbox.relay.enabled=false",
        "learning.speaking-grading.poll-ms=3600000", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class TestSpeakingGradingIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db").withPassword(UUID.randomUUID().toString());
    @Container
    static final GenericContainer<?> rabbit = new GenericContainer<>("rabbitmq:3.13-alpine")
            .withExposedPorts(5672).waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1))
            .withStartupTimeout(Duration.ofMinutes(2));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.rabbitmq.host", rabbit::getHost);
        registry.add("spring.rabbitmq.port", () -> rabbit.getMappedPort(5672));
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired RabbitTemplate broker;
    @Autowired AmqpAdmin admin;
    @Autowired GetTestGradesUseCase testGrades;
    @Autowired PlacementSpeakingJobStore jobs;
    @Autowired DeletedUserRepository deletedUsers;
    @Autowired AiResultReportRepository reports;

    private final UUID user = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        admin.purgeQueue(TestSpeakingGradingMessagingConfig.DLQ);
    }

    @Test
    void theLearnerSeesTheTestWaitingAndThenItsGrade() throws Exception {
        var request = request("assessment");
        sendRequest(request);
        await(() -> speaking() != null);
        assertEquals("PROCESSING", speaking().status());
        assertTrue(jobs.claimDue(10, 9, Instant.now().plusSeconds(3600), Instant.now().plusSeconds(3600)).isEmpty(),
                "Learning does not grade it too");

        sendAnswer(graded(request, "6.5"));
        await(() -> "GRADED".equals(speaking().status()));
        assertEquals(6.5, ((Number) speaking().result().get("overallBand")).doubleValue());

        sendAnswer(graded(request, "3.0"));
        sendRequest(request);
        awaitTaken();
        assertEquals(6.5, ((Number) speaking().result().get("overallBand")).doubleValue(), "the first answer is kept");

        jdbc.update("INSERT INTO ai_result_reports (id, user_id, subject_type, subject_id, reason, point_cost, due_at) "
                + "VALUES (?, ?, 'PLACEMENT_SPEAKING', ?, 'WRONG_SCORE', 0, now() + interval '72 hours')", UUID.randomUUID(), user, attempt);
        assertEquals("Describe your hometown.", reports.findByUser(user, 10, 0).getFirst().promptPreview());
    }

    @Test
    void anAnswerThatOvertakesItsRequestIsKept() throws Exception {
        var request = request("assessment");
        sendAnswer(graded(request, "6.0"));
        await(() -> speaking() != null);

        sendRequest(request);
        awaitTaken();
        assertEquals("GRADED", speaking().status());
    }

    @Test
    void aTestWithoutAGradeSaysWhy() throws Exception {
        var request = request("assessment");
        sendRequest(request);
        sendAnswer(answer(request, SpeakingGradeCompletedV1.FAILED, SpeakingGradeCompletedV1.NO_SPEECH, null));

        await(() -> speaking() != null && "FAILED".equals(speaking().status()));
        assertEquals("NO_SPEECH", speaking().failureCode());
        assertNull(speaking().result());
    }

    @Test
    void theRequestsOfOtherServicesAndTheTestsOfDeletedLearnersAreNotKept() throws Exception {
        sendRequest(request("learning"));
        deletedUsers.recordDeletion(UUID.randomUUID(), user, Instant.now());
        var request = request("assessment");
        sendRequest(request);
        sendAnswer(graded(request, "6.0"));
        awaitTaken();

        assertNull(speaking());
    }

    private TestGradesResult.Speaking speaking() {
        return testGrades.execute(user, attempt).speaking();
    }

    private SpeakingGradeRequestedV1 request(String requester) {
        return new SpeakingGradeRequestedV1(UUID.randomUUID(), SpeakingGradeRequestedV1.EVENT_TYPE, Instant.now(),
                requester + "-service", new SpeakingGradeRequestedV1.Data(requester, attempt, attempt, user,
                SpeakingGradeRequestedV1.PART, true, List.of(new SpeakingGradeRequestedV1.Recording(1, 1,
                "Describe your hometown.", "speaking/" + user + "/a.wav")), null, List.of()));
    }

    private static SpeakingGradeCompletedV1.Data graded(SpeakingGradeRequestedV1 request, String band) {
        BigDecimal value = new BigDecimal(band);
        return answer(request, SpeakingGradeCompletedV1.GRADED, null, new SpeakingGradeCompletedV1.Grade(value, List.of(),
                "ok", "IELTS_SPEAKING", 3, "s3", "a".repeat(64), Map.of("overallBand", value), Map.of()));
    }

    private static SpeakingGradeCompletedV1.Data answer(SpeakingGradeRequestedV1 request, String status, String code,
                                                        SpeakingGradeCompletedV1.Grade grade) {
        var data = request.data();
        return new SpeakingGradeCompletedV1.Data(request.eventId(), data.requester(), data.subjectId(), data.groupId(),
                data.userId(), status, code, grade);
    }

    private void sendRequest(SpeakingGradeRequestedV1 request) throws Exception {
        send(GradingMessaging.SPEAKING_REQUESTED_ROUTING_KEY, json.writeValueAsString(request));
    }

    private void sendAnswer(SpeakingGradeCompletedV1.Data data) throws Exception {
        send(GradingMessaging.speakingCompletedRoutingKey("assessment"), json.writeValueAsString(
                new SpeakingGradeCompletedV1(UUID.randomUUID(), SpeakingGradeCompletedV1.EVENT_TYPE, Instant.now(),
                        SpeakingGradeCompletedV1.SOURCE, data)));
    }

    private void send(String routingKey, String body) {
        broker.send(GradingMessaging.EXCHANGE, routingKey, MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8))
                .setContentType("application/json").build());
    }

    /** One consumer takes the messages in order, so a parked marker means every earlier one was handled. */
    private void awaitTaken() {
        send(GradingMessaging.SPEAKING_REQUESTED_ROUTING_KEY, "{}");
        Message marker = broker.receive(TestSpeakingGradingMessagingConfig.DLQ, WAIT.toMillis());
        assertNotNull(marker);
        assertEquals("{}", new String(marker.getBody(), StandardCharsets.UTF_8));
        assertNull(broker.receive(TestSpeakingGradingMessagingConfig.DLQ, 100));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        Instant end = Instant.now().plus(WAIT);
        while (!condition.getAsBoolean()) {
            assertTrue(Instant.now().isBefore(end), "the expected state was not reached in time");
            Thread.sleep(50);
        }
    }
}
