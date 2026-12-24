package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.ieltspath.learning.application.assessment.usecase.RecordTestSpeakingGradeUseCase;
import com.ieltspath.learning.application.assessment.usecase.RecordTestSpeakingGradeUseCase.Answer;
import com.ieltspath.learning.application.assessment.usecase.RecordTestSpeakingGradeUseCase.Sent;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Keeps Learning's copy of the test Speaking Assessment sends to grading-service, and of its grades. Each message is
 * acknowledged only once it is stored; the two may arrive in any order.
 */
@Component
public class TestSpeakingGradingListener {
    private static final Logger log = LoggerFactory.getLogger(TestSpeakingGradingListener.class);
    private static final DeadLetterParking PARKING = new DeadLetterParking(TestSpeakingGradingMessagingConfig.QUEUE,
            TestSpeakingGradingMessagingConfig.DLX, TestSpeakingGradingMessagingConfig.DLQ, "x-learning-failure");

    private final ObjectMapper json;
    private final RecordTestSpeakingGradeUseCase record;
    private final int maxAttempts;

    public TestSpeakingGradingListener(ObjectMapper json, RecordTestSpeakingGradeUseCase record,
                                       @Value("${learning.grading-service.max-delivery-attempts:5}") int maxAttempts) {
        this.json = json;
        this.record = record;
        this.maxAttempts = maxAttempts;
    }

    @RabbitListener(queues = TestSpeakingGradingMessagingConfig.QUEUE, ackMode = "MANUAL",
            autoStartup = "${learning.grading-service.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        Runnable step;
        try {
            step = read(json.readTree(message.getBody()));
        } catch (IOException | RuntimeException invalid) {
            PARKING.park(message, channel, "contract violation");
            return;
        }
        try {
            step.run();
            channel.basicAck(tag, false);
        } catch (RuntimeException failure) {
            int attempt = PARKING.previousFailures(message) + 1;
            log.warn("Test Speaking grading message could not be stored: attempt={}, errorType={}", attempt,
                    failure.getClass().getSimpleName());
            if (attempt >= maxAttempts) PARKING.park(message, channel, "delivery attempts exhausted");
            else channel.basicNack(tag, false, false);
        }
    }

    private Runnable read(JsonNode event) throws IOException {
        String requester = event.path("data").path("requester").asText();
        return switch (event.path("event_type").asText()) {
            case SpeakingGradeRequestedV1.EVENT_TYPE -> {
                // The queue also gets the requests of other services, Learning's own practice among them.
                if (!TestSpeakingGradingMessagingConfig.REQUESTER.equals(requester)) yield () -> { };
                Sent sent = sent(json.treeToValue(event, SpeakingGradeRequestedV1.class), event.toString());
                yield () -> record.execute(sent);
            }
            case SpeakingGradeCompletedV1.EVENT_TYPE -> {
                Answer answer = answer(json.treeToValue(event, SpeakingGradeCompletedV1.class));
                yield () -> record.execute(answer);
            }
            default -> throw invalid();
        };
    }

    private static Sent sent(SpeakingGradeRequestedV1 request, String payload) {
        var data = request.data();
        if (request.eventId() == null || data.subjectId() == null || data.userId() == null) throw invalid();
        return new Sent(request.eventId(), data.subjectId(), data.userId(), payload);
    }

    private static Answer answer(SpeakingGradeCompletedV1 event) {
        var data = event.data();
        if (data.requestId() == null || data.subjectId() == null || data.userId() == null
                || event.occurredAt() == null) throw invalid();
        if (SpeakingGradeCompletedV1.FAILED.equals(data.status())) {
            return new Answer(data.requestId(), data.subjectId(), data.userId(), null, data.failureCode(),
                    event.occurredAt());
        }
        if (!SpeakingGradeCompletedV1.GRADED.equals(data.status()) || data.grade() == null
                || data.grade().display() == null) throw invalid();
        return new Answer(data.requestId(), data.subjectId(), data.userId(), data.grade().display(), null,
                event.occurredAt());
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid test Speaking grading message");
    }
}
