package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.WritingGradeV1;
import com.ieltspath.events.grading.WritingGradingCompletedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.application.shared.port.LlmClient;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.usecase.FollowUpGradingRequestsUseCase;
import com.ieltspath.learning.application.writing.usecase.GetWritingSubmissionUseCase;
import com.ieltspath.learning.application.writing.usecase.SendEssaysForGradingUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitFreeWritingUseCase;
import com.ieltspath.learning.infrastructure.scheduler.WritingGradingJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * An essay sent to grading-service and its answer, through the real outbox, a real RabbitMQ and the real consumer. The
 * test plays grading-service: it reads the requests from a queue of its own and answers them.
 */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "learning.mastery.backfill-on-startup=false",
        "learning.league.close-enabled=false", "learning.rewards.relay-enabled=false",
        "learning.grading-service.writing-enabled=true", "learning.grading-service.max-delivery-attempts=1",
        "app.outbox.relay.enabled=true", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class WritingThroughGradingServiceIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final String REQUESTS = "test.writing-grading-requests";
    private static final UUID USER = UUID.randomUUID();
    private static final UUID VERSION = UUID.randomUUID();
    private static final UUID ESSAY = UUID.randomUUID();
    private static final String TEXT = ("The line graph shows that mobile phones became the most common device while "
            + "tablets appeared only after 2010. ").repeat(5);

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db").withPassword(UUID.randomUUID().toString());
    @Container
    static final GenericContainer<?> rabbit = new GenericContainer<>("rabbitmq:3.13-alpine")
            .withExposedPorts(5672).waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1))
            .withStartupTimeout(Duration.ofMinutes(2));
    private static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }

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
    @Autowired SubmitFreeWritingUseCase submit;
    @Autowired GetWritingSubmissionUseCase read;
    @Autowired SendEssaysForGradingUseCase send;
    @Autowired FollowUpGradingRequestsUseCase followUp;
    @Autowired WritingGradingJob ownGrading;
    @MockitoBean LearningContentClient content;
    @MockitoBean AccessClient access;
    @MockitoBean LlmClient llm;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE lesson_writing_submissions, llm_daily_usage, placement_speaking_outbox CASCADE");
        Queue requests = new Queue(REQUESTS, true);
        admin.declareQueue(requests);
        admin.declareBinding(BindingBuilder.bind(requests).to(new TopicExchange(GradingMessaging.EXCHANGE, true, false))
                .with(GradingMessaging.WRITING_REQUESTED_ROUTING_KEY));
        admin.purgeQueue(REQUESTS);
        admin.purgeQueue(WritingGradingCompletedMessagingConfig.DLQ);
        reset(content, access, llm);
        when(content.getPackageVersion(VERSION)).thenReturn(new PackageVersion(VERSION, UUID.randomUUID(),
                "PRACTICE_TEST", null, Map.of(), List.of(new Section(UUID.randomUUID(), "Task 1", "WRITING", null, 1,
                null, List.of(new Item(ESSAY, 1, "The line graph below shows device ownership.", null,
                        Map.of("type", "ESSAY", "task", "TASK_1", "minWords", 150, "passBand", 5.5,
                                "chartFacts", "Mobile phone: 1995 5%, 2015 95%."), "Model essay",
                        BigDecimal.ONE, List.of()))))));
        when(access.balance()).thenReturn(30L);
        when(access.debit(any(), anyInt(), any(), anyString(), any())).thenAnswer(invocation -> UUID.randomUUID());
    }

    @Test
    void anEssayIsSentOnceAndItsGradeIsChargedOnce() throws Exception {
        var essay = write(UUID.randomUUID());

        assertEquals(1, sendDue());
        assertEquals(0, sendDue(), "an essay already sent is not sent again");
        WritingGradingRequestedV1 request = nextRequest();

        assertEquals(essay.submissionId(), request.data().subjectId());
        assertEquals("learning", request.data().requester());
        assertFalse(request.data().countsAgainstDailyLimit(), "Learning counts practice essays itself");
        assertEquals(TEXT, request.data().essayText());
        assertEquals("TASK_1", request.data().prompt().task());
        assertEquals("Mobile phone: 1995 5%, 2015 95%.", request.data().prompt().chartFacts());
        assertEquals(1, unitsUsed());

        answer(request, graded(request, "6.0"));
        await(() -> "PAYMENT_PENDING".equals(status(essay)));
        verify(access, never()).debit(any(), anyInt(), any(), anyString(), any());

        var result = read.execute(USER, essay.submissionId());
        assertEquals("GRADED", result.status());
        assertTrue(result.passed());
        assertEquals(0, new BigDecimal("6.0").compareTo(result.overallBand()));

        answer(request, graded(request, "3.0"));
        awaitAnswersTaken();
        assertEquals(0, new BigDecimal("6.0").compareTo(read.execute(USER, essay.submissionId()).overallBand()));
        assertEquals(1, unitsUsed());
        verify(access, times(1)).debit(any(), anyInt(), any(), anyString(), any());
        verifyNoInteractions(llm);
    }

    @Test
    void anEssayThatCostsNothingIsSettledWithoutItsLearner() throws Exception {
        when(access.premium()).thenReturn(true);
        var essay = write(UUID.randomUUID());
        sendDue();
        WritingGradingRequestedV1 request = nextRequest();

        answer(request, graded(request, "5.0"));

        await(() -> "GRADED".equals(status(essay)));
        verify(access, never()).debit(any(), anyInt(), any(), anyString(), any());
    }

    @Test
    void aFailedEssayGivesItsUnitBackAndCanBeSentAgainUnderANewRequest() throws Exception {
        UUID learnerRequest = UUID.randomUUID();
        var essay = write(learnerRequest);
        sendDue();
        WritingGradingRequestedV1 first = nextRequest();

        answer(first, failed(first, "SOMETHING_NEW"));
        await(() -> "FAILED".equals(status(essay)));
        assertEquals("LLM_UNAVAILABLE", failureCode(essay), "clients know only Learning's own codes");
        assertEquals(0, unitsUsed());

        assertEquals("GRADING", write(learnerRequest).status());
        sendDue();
        WritingGradingRequestedV1 second = nextRequest();
        assertEquals(essay.submissionId(), second.data().subjectId());
        assertNotEquals(first.eventId(), second.eventId());

        answer(first, graded(first, "3.0"));
        awaitAnswersTaken();
        assertEquals("GRADING", status(essay), "the answer to the first request is not the one waited for");
        assertEquals(1, unitsUsed());

        answer(second, graded(second, "6.0"));
        await(() -> "PAYMENT_PENDING".equals(status(essay)));
        assertEquals(1, unitsUsed());
    }

    @Test
    void anEssayOverTheDailyLimitIsNotSent() {
        jdbc.update("INSERT INTO llm_daily_usage (user_id, usage_date, kind, count) VALUES (?, "
                + "(now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date, 'writing_grading', 20)", USER);
        var essay = write(UUID.randomUUID());

        assertEquals(1, sendDue());

        assertEquals("FAILED", status(essay));
        assertEquals("DAILY_LIMIT_REACHED", failureCode(essay));
        assertEquals(0, count("SELECT count(*) FROM placement_speaking_outbox"));
        assertEquals(20, unitsUsed());
    }

    @Test
    void anUnansweredEssayIsAskedForAgainThenGivenUpAndALateGradeIsIgnored() throws Exception {
        var essay = write(UUID.randomUUID());
        sendDue();
        WritingGradingRequestedV1 request = nextRequest();
        followUp.execute();
        assertEquals(1, count("SELECT count(*) FROM placement_speaking_outbox"), "it is too early to ask again");

        jdbc.update("UPDATE writing_grading_requests SET last_sent_at = now() - interval '6 minutes'");
        followUp.execute();
        assertEquals(request.eventId(), nextRequest().eventId(), "the same id, so it is not graded twice");
        assertEquals("GRADING", status(essay));

        // Long after the time that makes an essay graded here stale, the learner still cannot start a second grading.
        jdbc.update("UPDATE lesson_writing_submissions SET grading_started_at = now() - interval '14 minutes'");
        assertEquals("GRADING_IN_PROGRESS", assertThrows(LearningRequestException.class,
                () -> write(UUID.randomUUID())).getCode());
        assertEquals(0, ownGrading.gradeDue(), "an essay that was sent is not graded here too");

        jdbc.update("UPDATE writing_grading_requests SET sent_at = now() - interval '16 minutes'");
        followUp.execute();
        followUp.execute();
        assertEquals("FAILED", status(essay));
        assertEquals("GRADING_ABANDONED", failureCode(essay));
        assertEquals(0, unitsUsed());

        answer(request, graded(request, "6.0"));
        awaitAnswersTaken();
        assertEquals("FAILED", status(essay));
        assertEquals(0, unitsUsed());
        verifyNoInteractions(llm);
    }

    @Test
    void anEssayLearningIsGradingItselfIsLeftToThatAttempt() {
        var essay = write(UUID.randomUUID());
        jdbc.update("UPDATE lesson_writing_submissions SET claimed_at = now(), grading_attempts = 1");
        assertEquals(0, sendDue());

        jdbc.update("UPDATE lesson_writing_submissions SET claimed_at = now() - interval '5 minutes'");
        assertEquals(1, sendDue(), "the attempt never ended, so the essay is sent");
        assertNotNull(jdbc.queryForObject("SELECT grading_request_id FROM lesson_writing_submissions WHERE id = ?",
                UUID.class, essay.submissionId()));
    }

    @Test
    void anUnreadableAnswerIsParkedAndTheEssayKeepsWaiting() throws Exception {
        var essay = write(UUID.randomUUID());
        sendDue();
        WritingGradingRequestedV1 request = nextRequest();

        answer(request, new WritingGradingCompletedV1.Data(request.eventId(), "learning", essay.submissionId(), null,
                USER, WritingGradingCompletedV1.GRADED, null, "v3", null));

        assertNotNull(broker.receive(WritingGradingCompletedMessagingConfig.DLQ, WAIT.toMillis()));
        assertEquals("GRADING", status(essay));
        answer(request, graded(request, "6.0"));
        await(() -> "PAYMENT_PENDING".equals(status(essay)));
    }

    private WritingSubmissionResult write(UUID learnerRequest) {
        return submit.execute(USER, VERSION, ESSAY, learnerRequest, TEXT);
    }

    private int sendDue() {
        return send.execute(10, Instant.now().minusSeconds(120));
    }

    private WritingGradingRequestedV1 nextRequest() throws Exception {
        Message message = broker.receive(REQUESTS, WAIT.toMillis());
        assertNotNull(message, "no request reached the broker");
        var request = json.readValue(message.getBody(), WritingGradingRequestedV1.class);
        assertEquals(WritingGradingRequestedV1.EVENT_TYPE, request.eventType());
        return request;
    }

    private void answer(WritingGradingRequestedV1 request, WritingGradingCompletedV1.Data data) throws Exception {
        var event = new WritingGradingCompletedV1(UUID.randomUUID(), WritingGradingCompletedV1.EVENT_TYPE, Instant.now(),
                WritingGradingCompletedV1.SOURCE, data);
        broker.send(GradingMessaging.EXCHANGE,
                GradingMessaging.writingCompletedRoutingKey(request.data().requester()),
                MessageBuilder.withBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8))
                        .setContentType("application/json").build());
    }

    private static WritingGradingCompletedV1.Data graded(WritingGradingRequestedV1 request, String band) {
        BigDecimal value = new BigDecimal(band);
        var criteria = List.of("TA", "CC", "LR", "GRA").stream().map(code -> new WritingGradeV1.Criterion(code, value,
                List.of("s"), List.of("i"), null, List.of(), List.of(), null, null)).toList();
        var grade = new WritingGradeV1(criteria, List.of(), "ok", value, List.of(), null, "model", List.of(), List.of(),
                List.of(), null, null, List.of(), List.of(), null);
        return new WritingGradingCompletedV1.Data(request.eventId(), request.data().requester(),
                request.data().subjectId(), null, request.data().userId(), WritingGradingCompletedV1.GRADED, null, "v3",
                grade);
    }

    private static WritingGradingCompletedV1.Data failed(WritingGradingRequestedV1 request, String code) {
        return new WritingGradingCompletedV1.Data(request.eventId(), request.data().requester(),
                request.data().subjectId(), null, request.data().userId(), WritingGradingCompletedV1.FAILED, code, null,
                null);
    }

    /** Leaves the consumer time to take an answer that must change nothing, and checks that it was not refused. */
    private void awaitAnswersTaken() throws Exception {
        await(() -> {
            var queue = admin.getQueueInfo(WritingGradingCompletedMessagingConfig.QUEUE);
            return queue != null && queue.getMessageCount() == 0;
        });
        Thread.sleep(500);
        assertNull(broker.receive(WritingGradingCompletedMessagingConfig.DLQ, 100));
    }

    private String status(WritingSubmissionResult essay) {
        return jdbc.queryForObject("SELECT status FROM lesson_writing_submissions WHERE id = ?", String.class,
                essay.submissionId());
    }

    private String failureCode(WritingSubmissionResult essay) {
        return jdbc.queryForObject("SELECT failure_code FROM lesson_writing_submissions WHERE id = ?", String.class,
                essay.submissionId());
    }

    private int unitsUsed() {
        return count("SELECT coalesce(sum(count), 0) FROM llm_daily_usage WHERE kind = 'writing_grading'");
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        Instant end = Instant.now().plus(WAIT);
        while (!condition.getAsBoolean()) {
            assertTrue(Instant.now().isBefore(end), "the expected state was not reached in time");
            Thread.sleep(50);
        }
    }
}
