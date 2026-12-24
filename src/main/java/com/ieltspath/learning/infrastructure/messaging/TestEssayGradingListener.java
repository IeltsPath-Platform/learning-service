package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.grading.WritingGradingCompletedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.ieltspath.learning.application.assessment.usecase.RecordSentTestEssayUseCase;
import com.ieltspath.learning.application.assessment.usecase.RecordTestEssayGradeUseCase;
import com.ieltspath.learning.application.assessment.usecase.RecordTestEssayGradeUseCase.Answer;
import com.ieltspath.learning.application.writing.port.TestEssayGradeStore.SentEssay;
import com.ieltspath.learning.application.writing.service.WritingGradingContractMapper;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Keeps Learning's copy of the test essays Assessment sends to grading-service, and of their grades. Each message is
 * acknowledged only once it is stored; an answer whose essay is not there yet is tried again.
 */
@Component
public class TestEssayGradingListener {
    private static final Logger log = LoggerFactory.getLogger(TestEssayGradingListener.class);
    private static final DeadLetterParking PARKING = new DeadLetterParking(TestEssayGradingMessagingConfig.QUEUE,
            TestEssayGradingMessagingConfig.DLX, TestEssayGradingMessagingConfig.DLQ, "x-learning-failure");

    private final ObjectMapper json;
    private final WritingGradingContractMapper contract;
    private final RecordSentTestEssayUseCase recordEssay;
    private final RecordTestEssayGradeUseCase recordGrade;
    private final int maxAttempts;

    public TestEssayGradingListener(ObjectMapper json, WritingGradingContractMapper contract,
                                    RecordSentTestEssayUseCase recordEssay, RecordTestEssayGradeUseCase recordGrade,
                                    @Value("${learning.grading-service.max-delivery-attempts:5}") int maxAttempts) {
        this.json = json;
        this.contract = contract;
        this.recordEssay = recordEssay;
        this.recordGrade = recordGrade;
        this.maxAttempts = maxAttempts;
    }

    @RabbitListener(queues = TestEssayGradingMessagingConfig.QUEUE, ackMode = "MANUAL",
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
            log.warn("Test essay grading message could not be stored: attempt={}, errorType={}", attempt,
                    failure.getClass().getSimpleName());
            if (attempt >= maxAttempts) PARKING.park(message, channel, "delivery attempts exhausted");
            else channel.basicNack(tag, false, false);
        }
    }

    private Runnable read(JsonNode event) throws IOException {
        String requester = event.path("data").path("requester").asText();
        return switch (event.path("event_type").asText()) {
            case WritingGradingRequestedV1.EVENT_TYPE -> {
                // The queue also gets the requests of other services, Learning's own practice essays among them.
                if (!TestEssayGradingMessagingConfig.REQUESTER.equals(requester)) yield () -> { };
                SentEssay essay = essay(json.treeToValue(event, WritingGradingRequestedV1.class));
                yield () -> recordEssay.execute(essay);
            }
            case WritingGradingCompletedV1.EVENT_TYPE -> {
                Answer answer = answer(json.treeToValue(event, WritingGradingCompletedV1.class));
                yield () -> recordGrade.execute(answer);
            }
            default -> throw invalid();
        };
    }

    private static SentEssay essay(WritingGradingRequestedV1 request) {
        var data = request.data();
        var prompt = data.prompt();
        if (request.eventId() == null || data.groupId() == null || data.subjectId() == null || data.userId() == null
                || prompt == null || prompt.questionVersionId() == null || prompt.stem() == null || prompt.task() == null
                || data.essayText() == null) throw invalid();
        return new SentEssay(request.eventId(), data.groupId(), data.subjectId(), data.userId(),
                prompt.questionVersionId(), prompt.stem(), prompt.task(), prompt.passBand(), data.essayText());
    }

    private Answer answer(WritingGradingCompletedV1 event) {
        var data = event.data();
        if (data.requestId() == null || data.userId() == null || event.occurredAt() == null) throw invalid();
        if (WritingGradingCompletedV1.FAILED.equals(data.status())) {
            return new Answer(data.requestId(), data.userId(), null, data.failureCode(), event.occurredAt());
        }
        if (!WritingGradingCompletedV1.GRADED.equals(data.status()) || data.grade() == null
                || data.grade().criteria() == null || data.grade().corrections() == null) throw invalid();
        return new Answer(data.requestId(), data.userId(), contract.toGrade(data.grade()), null, event.occurredAt());
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid test essay grading message");
    }
}
