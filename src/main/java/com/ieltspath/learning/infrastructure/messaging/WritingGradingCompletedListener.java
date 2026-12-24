package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.grading.WritingGradingCompletedV1;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.ieltspath.learning.application.writing.service.WritingGradingContractMapper;
import com.ieltspath.learning.application.writing.usecase.ApplyWritingGradeUseCase;
import com.ieltspath.learning.application.writing.usecase.ApplyWritingGradeUseCase.Answer;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Takes the answers of grading-service, and acknowledges each only once it is recorded. */
@Component
public class WritingGradingCompletedListener {
    private static final Logger log = LoggerFactory.getLogger(WritingGradingCompletedListener.class);
    private static final DeadLetterParking PARKING = new DeadLetterParking(
            WritingGradingCompletedMessagingConfig.QUEUE, WritingGradingCompletedMessagingConfig.DLX,
            WritingGradingCompletedMessagingConfig.DLQ, "x-learning-failure");

    private final ObjectMapper json;
    private final WritingGradingContractMapper contract;
    private final ApplyWritingGradeUseCase apply;
    private final int maxAttempts;

    public WritingGradingCompletedListener(ObjectMapper json, WritingGradingContractMapper contract,
                                           ApplyWritingGradeUseCase apply,
                                           @Value("${learning.grading-service.max-delivery-attempts:5}") int maxAttempts) {
        this.json = json;
        this.contract = contract;
        this.apply = apply;
        this.maxAttempts = maxAttempts;
    }

    @RabbitListener(queues = WritingGradingCompletedMessagingConfig.QUEUE, ackMode = "MANUAL",
            autoStartup = "${learning.grading-service.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        Answer answer;
        try {
            answer = answer(json.readValue(message.getBody(), WritingGradingCompletedV1.class));
        } catch (IOException | RuntimeException invalid) {
            PARKING.park(message, channel, "contract violation");
            return;
        }
        try {
            var outcome = apply.execute(answer);
            log.info("Writing grading answer received: requestId={}, outcome={}", answer.requestId(), outcome);
            channel.basicAck(tag, false);
        } catch (RuntimeException failure) {
            int attempt = PARKING.previousFailures(message) + 1;
            log.warn("Writing grading answer could not be recorded: requestId={}, attempt={}, errorType={}",
                    answer.requestId(), attempt, failure.getClass().getSimpleName());
            if (attempt >= maxAttempts) PARKING.park(message, channel, "delivery attempts exhausted");
            else channel.basicNack(tag, false, false);
        }
    }

    private Answer answer(WritingGradingCompletedV1 event) {
        var data = event.data();
        if (data == null || data.requestId() == null
                || !WritingGradingCompletedV1.EVENT_TYPE.equals(event.eventType())) throw invalid();
        if (WritingGradingCompletedV1.FAILED.equals(data.status())) {
            return Answer.failed(data.requestId(), data.failureCode());
        }
        // Only a short answer (graded on its checklist) has no overall band.
        if (!WritingGradingCompletedV1.GRADED.equals(data.status()) || data.grade() == null
                || data.grade().criteria() == null || data.grade().corrections() == null
                || (data.grade().overallBand() == null && !data.grade().criteria().isEmpty())) throw invalid();
        return new Answer(data.requestId(), contract.toGrade(data.grade()), data.promptVersion(), null);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid Writing grading answer");
    }
}