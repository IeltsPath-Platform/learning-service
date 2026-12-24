package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePoint;
import com.ieltspath.learning.application.speaking.port.SpeechAnalysisClient;
import com.ieltspath.learning.application.speaking.service.SpeakingGrader;
import com.ieltspath.learning.application.speaking.service.SpeakingGradingContext;
import com.ieltspath.learning.application.speaking.service.SpeakingGradingInput;
import com.ieltspath.learning.application.speaking.usecase.FollowUpSpeakingGradingUseCase;
import com.ieltspath.learning.application.speaking.usecase.SendSpeakingForGradingUseCase;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A Speaking submission sent to grading-service and its answer, through the real outbox, a real RabbitMQ and the real
 * consumer. The test plays grading-service. The switch itself is off so that only the test decides when to send.
 */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "learning.mastery.backfill-on-startup=false",
        "learning.league.close-enabled=false", "learning.rewards.relay-enabled=false",
        "learning.grading-service.max-delivery-attempts=1", "learning.grading-service.follow-up-ms=3600000",
        "app.outbox.relay.enabled=true", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class SpeakingThroughGradingServiceIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final String REQUESTS = "test.speaking-grading-requests";
    private static final String CHECKSUM = "a".repeat(64);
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
    @Autowired SpeakingSubmissionRepository submissions;
    @Autowired SendSpeakingForGradingUseCase send;
    @Autowired FollowUpSpeakingGradingUseCase followUp;
    @MockitoBean AccessClient access;
    @MockitoBean SpeechAnalysisClient speech;
    @MockitoBean SpeakingGrader grader;

    private final UUID user = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE speaking_submissions, llm_daily_usage, placement_speaking_outbox CASCADE");
        Queue requests = new Queue(REQUESTS, true);
        admin.declareQueue(requests);
        admin.declareBinding(BindingBuilder.bind(requests).to(new TopicExchange(GradingMessaging.EXCHANGE, true, false))
                .with(GradingMessaging.SPEAKING_REQUESTED_ROUTING_KEY));
        admin.purgeQueue(REQUESTS);
        admin.purgeQueue(SpeakingGradeCompletedMessagingConfig.DLQ);
        reset(access, speech, grader);
    }

    @Test
    void aSubmissionIsSentOnceAndItsGradeIsStoredOnce() throws Exception {
        UUID id = completed(user);

        assertEquals(1, send.execute(10));
        assertEquals(0, send.execute(10), "a submission already sent is not sent again");
        SpeakingGradeRequestedV1 request = nextRequest();

        var data = request.data();
        assertEquals("learning", data.requester());
        assertEquals(id, data.subjectId());
        assertEquals(user, data.userId());
        assertEquals("PART", data.scope());
        assertFalse(data.overallBandRequired(), "practice has an overall band only for a whole test");
        assertEquals(List.of("Where do you live?", "Do you work?"),
                data.recordings().stream().map(SpeakingGradeRequestedV1.Recording::question).toList());
        assertEquals("practice/" + user + "/a.wav", data.recordings().getFirst().objectKey());
        assertEquals(List.of(new SpeakingGradeRequestedV1.ErrorType("SPK_TENSE", "Tense")), data.errorTypes());
        assertEquals("SPK.FLU", data.learner().catalog().getFirst().code());
        assertEquals(SpeakingSubmissionStatus.GRADING, stored(id).status());
        assertEquals(1, unitsUsed());

        answer(request, graded(request, "6.0"));
        await(() -> stored(id).status() == SpeakingSubmissionStatus.PAYMENT_PENDING);
        SpeakingSubmission graded = stored(id);
        assertEquals("IELTS_SPEAKING", graded.rubricCode());
        assertEquals(3, graded.rubricVersion());
        assertEquals(CHECKSUM, graded.promptChecksum());
        assertEquals("good", ((Map<?, ?>) graded.result().get("display")).get("summary"));
        assertEquals(true, ((Map<?, ?>) graded.result().get("signals")).get("usableAsEvidence"));

        answer(request, graded(request, "3.0"));
        awaitAnswersTaken();
        assertEquals(0, new BigDecimal("6.0").compareTo(stored(id).overallBand()));
        assertEquals(1, unitsUsed());
        verifyNoInteractions(speech, grader);
    }

    @Test
    void aSubmissionWithoutAGradeGivesItsUnitBackUnderACodeTheClientsKnow() throws Exception {
        assertEquals("NO_SPEECH", failureAfter("NO_SPEECH", SpeakingSubmissionStatus.ABANDONED));
        assertEquals("TRANSCRIPT_TOO_LONG", failureAfter("TRANSCRIPT_TOO_LONG", SpeakingSubmissionStatus.NEEDS_EXAMINER));
        assertEquals("RUBRIC_UNUSABLE", failureAfter("RUBRIC_UNAVAILABLE", SpeakingSubmissionStatus.NEEDS_EXAMINER));
        assertEquals("INVALID_GRADE", failureAfter("INVALID_RESULT", SpeakingSubmissionStatus.NEEDS_EXAMINER));
        assertEquals("MAX_ATTEMPTS_REACHED", failureAfter("SOMETHING_NEW", SpeakingSubmissionStatus.NEEDS_EXAMINER));
        assertEquals(0, unitsUsed());
    }

    @Test
    void aSubmissionOverTheDailyLimitWaitsAndPremiumRaisesTheLimit() {
        jdbc.update("INSERT INTO llm_daily_usage (user_id, usage_date, kind, count) VALUES (?, "
                + "(now() AT TIME ZONE 'Asia/Ho_Chi_Minh')::date, 'speaking_grading', 5)", user);
        UUID id = completed(user);

        assertEquals(0, send.execute(10));
        assertEquals("DAILY_LIMIT_REACHED", stored(id).failureCode());
        assertEquals(SpeakingSubmissionStatus.FAILED_RETRYABLE, stored(id).status());
        assertEquals(0, count("SELECT count(*) FROM placement_speaking_outbox"));

        when(access.premiumOf(user)).thenReturn(true);
        assertEquals(0, send.execute(10), "it is looked at again only after the retry delay");
        jdbc.update("UPDATE speaking_submissions SET updated_at = now() - interval '1 minute'");
        assertEquals(1, send.execute(10));
        assertEquals(6, unitsUsed());
    }

    @Test
    void anUnansweredSubmissionIsAskedForAgainThenGivenUpAndALateGradeIsIgnored() throws Exception {
        UUID id = completed(user);
        send.execute(10);
        SpeakingGradeRequestedV1 request = nextRequest();
        followUp.execute();
        assertEquals(1, count("SELECT count(*) FROM placement_speaking_outbox"), "it is too early to ask again");

        jdbc.update("UPDATE speaking_grading_requests SET last_sent_at = now() - interval '6 minutes'");
        followUp.execute();
        assertEquals(request.eventId(), nextRequest().eventId(), "the same id, so it is not graded twice");

        jdbc.update("UPDATE speaking_grading_requests SET sent_at = now() - interval '29 minutes'");
        followUp.execute();
        assertEquals(SpeakingSubmissionStatus.GRADING, stored(id).status());

        jdbc.update("UPDATE speaking_grading_requests SET sent_at = now() - interval '31 minutes'");
        followUp.execute();
        followUp.execute();
        assertEquals("MAX_ATTEMPTS_REACHED", stored(id).failureCode());
        assertTrue(stored(id).canRequestExaminerFallback());
        assertEquals("NO_ANSWER", jdbc.queryForObject("SELECT outcome FROM speaking_grading_requests", String.class));
        assertEquals(0, unitsUsed());

        answer(request, graded(request, "6.0"));
        awaitAnswersTaken();
        assertEquals(SpeakingSubmissionStatus.NEEDS_EXAMINER, stored(id).status());
        assertEquals(0, unitsUsed());
    }

    @Test
    void whatLearningGradesItselfAndWhatWasSentAreKeptApart() {
        UUID id = completed(user);
        assertEquals(id, submissions.claimNext(longAgo(), longAgo(), 2).orElseThrow().id());
        assertEquals(0, send.execute(10), "Learning is grading it");

        jdbc.update("UPDATE speaking_submissions SET updated_at = now() - interval '3 minutes'");
        assertEquals(1, send.execute(10), "the attempt never ended, so the submission is sent");

        jdbc.update("UPDATE speaking_submissions SET updated_at = now() - interval '20 minutes', grading_attempts = 9");
        assertTrue(submissions.claimNext(Instant.now(), Instant.now(), 2).isEmpty());
        assertEquals(SpeakingSubmissionStatus.GRADING, stored(id).status(), "it waits for its answer");
    }

    @Test
    void anUnreadableAnswerIsParkedAndTheSubmissionKeepsWaiting() throws Exception {
        UUID id = completed(user);
        send.execute(10);
        SpeakingGradeRequestedV1 request = nextRequest();

        answer(request, data(request, SpeakingGradeCompletedV1.GRADED, null, null));

        assertNotNull(broker.receive(SpeakingGradeCompletedMessagingConfig.DLQ, WAIT.toMillis()));
        assertEquals(SpeakingSubmissionStatus.GRADING, stored(id).status());
    }

    /** What the submission says after grading-service answered with {@code code}. */
    private String failureAfter(String code, SpeakingSubmissionStatus expected) throws Exception {
        UUID id = completed(UUID.randomUUID());
        send.execute(10);
        SpeakingGradeRequestedV1 request = nextRequest();
        answer(request, data(request, SpeakingGradeCompletedV1.FAILED, code, null));
        await(() -> stored(id).status() == expected);
        return stored(id).failureCode();
    }

    /** A submission with both recordings stored, as the learner's own request leaves it. */
    private UUID completed(UUID learner) {
        Instant now = Instant.now();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var submission = SpeakingSubmission.start(UUID.randomUUID(), learner, UUID.randomUUID(), UUID.randomUUID(),
                SpeakingScope.PART, 5, now, List.of(
                        SpeakingRecording.expected(first, UUID.randomUUID(), 1, 1, "Where do you live?"),
                        SpeakingRecording.expected(second, UUID.randomUUID(), 1, 2, "Do you work?")), now);
        submissions.save(submission);
        submission.attachRecording(first, 1, "practice/" + learner + "/a.wav", "audio/wav", 100, 3000, now);
        submission.attachRecording(second, 1, "practice/" + learner + "/b.wav", "audio/wav", 100, 3000, now);
        submission.complete(now);
        submissions.save(submission);
        submissions.saveGradingContext(submission.id(), context());
        return submission.id();
    }

    private String context() {
        try {
            return json.writeValueAsString(new SpeakingGradingContext(
                    List.of(new SpeakingGradingInput.ErrorOption("SPK_TENSE", "Tense")),
                    List.of(json.convertValue(Map.of("id", UUID.randomUUID(), "code", "SPK.FLU", "skill", "SPEAKING",
                            "canDo", "Can speak at length"), KnowledgePoint.class))));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private SpeakingSubmission stored(UUID id) {
        return submissions.findById(id).orElseThrow();
    }

    private static Instant longAgo() {
        return Instant.now().minus(Duration.ofHours(1));
    }

    private SpeakingGradeRequestedV1 nextRequest() throws Exception {
        Message message = broker.receive(REQUESTS, WAIT.toMillis());
        assertNotNull(message, "no request reached the broker");
        return json.readValue(message.getBody(), SpeakingGradeRequestedV1.class);
    }

    private void answer(SpeakingGradeRequestedV1 request, SpeakingGradeCompletedV1.Data data) throws Exception {
        var event = new SpeakingGradeCompletedV1(UUID.randomUUID(), SpeakingGradeCompletedV1.EVENT_TYPE, Instant.now(),
                SpeakingGradeCompletedV1.SOURCE, data);
        broker.send(GradingMessaging.EXCHANGE,
                GradingMessaging.speakingCompletedRoutingKey(request.data().requester()),
                MessageBuilder.withBody(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8))
                        .setContentType("application/json").build());
    }

    private static SpeakingGradeCompletedV1.Data graded(SpeakingGradeRequestedV1 request, String band) {
        BigDecimal value = new BigDecimal(band);
        return data(request, SpeakingGradeCompletedV1.GRADED, null, new SpeakingGradeCompletedV1.Grade(value,
                List.of(new SpeakingGradeCompletedV1.Criterion("FC", value, "ok")), "good", "IELTS_SPEAKING", 3, "s3",
                CHECKSUM, Map.of("summary", "good", "overallBand", value), Map.of("usableAsEvidence", true)));
    }

    private static SpeakingGradeCompletedV1.Data data(SpeakingGradeRequestedV1 request, String status, String code,
                                                      SpeakingGradeCompletedV1.Grade grade) {
        return new SpeakingGradeCompletedV1.Data(request.eventId(), request.data().requester(),
                request.data().subjectId(), request.data().groupId(), request.data().userId(), status, code, grade);
    }

    /** Leaves the consumer time to take an answer that must change nothing, and checks that it was not refused. */
    private void awaitAnswersTaken() throws Exception {
        await(() -> {
            var queue = admin.getQueueInfo(SpeakingGradeCompletedMessagingConfig.QUEUE);
            return queue != null && queue.getMessageCount() == 0;
        });
        Thread.sleep(500);
        assertNull(broker.receive(SpeakingGradeCompletedMessagingConfig.DLQ, 100));
    }

    private int unitsUsed() {
        return count("SELECT coalesce(sum(count), 0) FROM llm_daily_usage WHERE kind = 'speaking_grading'");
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
