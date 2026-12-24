package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.WritingGradeV1;
import com.ieltspath.events.grading.WritingGradingCompletedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.assessment.usecase.GetTestGradesUseCase;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup;
import com.ieltspath.learning.domain.shared.repository.DeletedUserRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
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
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Learning's copy of the test essays grading-service grades, through a real RabbitMQ and the real consumer. */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "learning.mastery.backfill-on-startup=false",
        "learning.league.close-enabled=false", "learning.rewards.relay-enabled=false",
        "learning.grading-service.max-delivery-attempts=3", "learning.grading-service.retry-delay-ms=1000",
        "app.outbox.relay.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class TestEssayGradingIntegrationTest {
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
    @Autowired AssessmentEssayLookup lookup;
    @Autowired AiResultSubjects subjects;
    @Autowired DeletedUserRepository deletedUsers;

    private final UUID user = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        admin.purgeQueue(TestEssayGradingMessagingConfig.DLQ);
    }

    @Test
    void theLearnerReadsEachEssayInTheOrderOfTheTestOnceItIsGraded() throws Exception {
        var task1 = request("assessment", "TASK_1", "The chart shows growth.");
        var task2 = request("assessment", "TASK_2", "Some people agree with it.");
        sendRequest(task2);
        sendRequest(task1);
        await(() -> lookup.essayQuestionVersions(user, attempt).size() == 2);
        assertEquals(Set.of(task1.data().prompt().questionVersionId(), task2.data().prompt().questionVersionId()),
                lookup.essayQuestionVersions(user, attempt), "the essays are known before they are graded");
        assertTrue(testGrades.execute(user, attempt).writing().isEmpty());

        sendAnswer(answer(task2, "6.5"));
        await(() -> testGrades.execute(user, attempt).writing().size() == 1);
        sendAnswer(answer(task1, "5.0"));
        await(() -> testGrades.execute(user, attempt).writing().size() == 2);

        List<TestEssayGrade> essays = testGrades.execute(user, attempt).writing();
        assertEquals(List.of("TASK_1", "TASK_2"), essays.stream().map(TestEssayGrade::task).toList());
        TestEssayGrade second = essays.get(1);
        assertEquals(task2.data().subjectId(), second.attemptItemId());
        assertEquals(5, second.wordCount());
        assertEquals("Some people agree with it.", second.essayText());
        assertEquals(0, new BigDecimal("6.5").compareTo(second.grade().overallBand()));
        assertTrue(second.passed());
        assertFalse(essays.get(0).passed(), "the pass band is 6.0");
        assertTrue(testGrades.execute(UUID.randomUUID(), attempt).writing().isEmpty(), "another learner sees nothing");
        var reported = subjects.find(user, AiResultSubjectType.ASSESSMENT_ESSAY, second.attemptItemId()).orElseThrow();
        assertTrue(reported.reportable());
        assertEquals(attempt, reported.attemptId());
        assertNotNull(reported.gradedAt());
    }

    @Test
    void anAnswerThatOvertakesItsEssayIsTakenOnceTheEssayIsThere() throws Exception {
        var request = request("assessment", "TASK_2", "An essay.");
        sendAnswer(answer(request, "6.0"));
        await(() -> admin.getQueueInfo(TestEssayGradingMessagingConfig.RETRY_QUEUE).getMessageCount() == 1);

        sendRequest(request);

        await(() -> testGrades.execute(user, attempt).writing().size() == 1);
    }

    @Test
    void anAnswerWhoseEssayNeverComesIsParked() throws Exception {
        sendAnswer(answer(request("assessment", "TASK_2", "An essay."), "6.0"));

        assertNotNull(broker.receive(TestEssayGradingMessagingConfig.DLQ, WAIT.toMillis()));
    }

    @Test
    void theFirstAnswerIsKeptAndAnEssaySentAgainChangesNothing() throws Exception {
        var request = request("assessment", "TASK_2", "An essay.");
        sendRequest(request);
        sendAnswer(answer(request, "6.0"));
        await(() -> testGrades.execute(user, attempt).writing().size() == 1);

        sendRequest(request);
        sendAnswer(answer(request, "3.0"));
        awaitTaken();

        assertEquals(0, new BigDecimal("6.0").compareTo(testGrades.execute(user, attempt).writing().getFirst().grade()
                .overallBand()));
    }

    @Test
    void anEssayWithoutAGradeIsNotShownAndCannotBeReported() throws Exception {
        var request = request("assessment", "TASK_2", "An essay.");
        sendRequest(request);
        var data = request.data();
        sendAnswer(new WritingGradingCompletedV1.Data(request.eventId(), "assessment", data.subjectId(), attempt, user,
                "FAILED", "DAILY_LIMIT_REACHED", null, null));

        await(() -> "FAILED".equals(lookup.find(user, data.subjectId())
                .map(AssessmentEssayLookup.EssayRecord::jobStatus).orElse(null)));
        assertTrue(testGrades.execute(user, attempt).writing().isEmpty());
        assertFalse(subjects.find(user, AiResultSubjectType.ASSESSMENT_ESSAY, data.subjectId()).orElseThrow().reportable());
        assertEquals("DAILY_LIMIT_REACHED", jdbc.queryForObject("SELECT failure_code FROM test_essay_grades WHERE "
                + "request_id = ?", String.class, request.eventId()));
    }

    @Test
    void theRequestsOfOtherServicesAndTheEssaysOfDeletedLearnersAreNotKept() throws Exception {
        sendRequest(request("learning", "TASK_2", "A practice essay."));
        deletedUsers.recordDeletion(UUID.randomUUID(), user, Instant.now());
        var request = request("assessment", "TASK_2", "An essay.");
        sendRequest(request);
        sendAnswer(answer(request, "6.0"));
        awaitTaken();

        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM test_essay_grades WHERE user_id = ?", Integer.class,
                user));
    }

    @Test
    void theEssaysLearningGradedItselfAreStillRead() throws Exception {
        UUID item = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        var old = new EssayGradingRequestedV1(UUID.randomUUID(), EssayGradingRequestedV1.EVENT_TYPE, Instant.now(),
                EssayGradingRequestedV1.SOURCE, new EssayGradingRequestedV1.Data(attempt, user, List.of(
                new EssayGradingRequestedV1.Item(item, question, "Discuss.", "TASK_2", 250, null, null, List.of(),
                        "An old essay."))));
        String grade = "[{\"attemptItemId\":\"" + item + "\",\"task\":\"TASK_2\",\"wordCount\":3,\"essayText\":"
                + "\"An old essay.\",\"grade\":{\"criteria\":[],\"corrections\":[],\"summary\":\"ok\",\"overallBand\":6.0}}]";
        jdbc.update("INSERT INTO essay_grading_jobs (event_id, attempt_id, user_id, payload, status, result, completed_at) "
                + "VALUES (?, ?, ?, CAST(? AS jsonb), 'GRADED', CAST(? AS jsonb), now())", old.eventId(), attempt, user,
                json.writeValueAsString(old), grade);

        assertEquals(item, testGrades.execute(user, attempt).writing().getFirst().attemptItemId());
        assertEquals(Set.of(question), lookup.essayQuestionVersions(user, attempt));
        assertEquals("Discuss.", lookup.find(user, item).orElseThrow().stem());
    }

    private WritingGradingRequestedV1 request(String requester, String task, String essay) {
        return new WritingGradingRequestedV1(UUID.randomUUID(), WritingGradingRequestedV1.EVENT_TYPE, Instant.now(),
                requester + "-service", new WritingGradingRequestedV1.Data(requester, UUID.randomUUID(), attempt, user, true,
                new WritingGradingRequestedV1.Prompt(UUID.randomUUID(), "Discuss.", task, 250, null, new BigDecimal("6.0"),
                        null, List.of(), null, List.of()), essay));
    }

    private WritingGradingCompletedV1.Data answer(WritingGradingRequestedV1 request, String band) {
        BigDecimal value = new BigDecimal(band);
        var criteria = List.of("TR", "CC", "LR", "GRA").stream().map(code -> new WritingGradeV1.Criterion(code, value,
                List.of("s"), List.of("i"), null, List.of(), List.of(), null, null)).toList();
        var grade = new WritingGradeV1(criteria, List.of(), "ok", value, List.of(), null, "model", List.of(), List.of(),
                List.of(), null, null, List.of(), List.of(), null);
        return new WritingGradingCompletedV1.Data(request.eventId(), "assessment", request.data().subjectId(), attempt,
                user, WritingGradingCompletedV1.GRADED, null, "v3", grade);
    }

    private void sendRequest(WritingGradingRequestedV1 request) throws Exception {
        send(GradingMessaging.WRITING_REQUESTED_ROUTING_KEY, json.writeValueAsString(request));
    }

    private void sendAnswer(WritingGradingCompletedV1.Data data) throws Exception {
        send(GradingMessaging.writingCompletedRoutingKey("assessment"), json.writeValueAsString(
                new WritingGradingCompletedV1(UUID.randomUUID(), WritingGradingCompletedV1.EVENT_TYPE, Instant.now(),
                        WritingGradingCompletedV1.SOURCE, data)));
    }

    private void send(String routingKey, String body) {
        broker.send(GradingMessaging.EXCHANGE, routingKey, MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8))
                .setContentType("application/json").build());
    }

    /** One consumer takes the messages in order, so a parked marker means every earlier one was handled. */
    private void awaitTaken() {
        send(GradingMessaging.WRITING_REQUESTED_ROUTING_KEY, "{}");
        Message marker = broker.receive(TestEssayGradingMessagingConfig.DLQ, WAIT.toMillis());
        assertNotNull(marker);
        assertEquals("{}", new String(marker.getBody(), StandardCharsets.UTF_8));
        assertNull(broker.receive(TestEssayGradingMessagingConfig.DLQ, 100));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        Instant end = Instant.now().plus(WAIT);
        while (!condition.getAsBoolean()) {
            assertTrue(Instant.now().isBefore(end), "the expected state was not reached in time");
            Thread.sleep(50);
        }
    }
}
