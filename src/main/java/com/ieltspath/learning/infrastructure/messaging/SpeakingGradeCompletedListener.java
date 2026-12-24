package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.ieltspath.learning.application.speaking.usecase.ApplySpeakingGradeUseCase;
import com.ieltspath.learning.application.speaking.usecase.ApplySpeakingGradeUseCase.Answer;
import com.ieltspath.learning.application.speaking.usecase.ApplySpeakingGradeUseCase.Grade;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Takes the Speaking answers of grading-service, and acknowledges each only once it is recorded. */
@Component
public class SpeakingGradeCompletedListener {
    private static final Logger log = LoggerFactory.getLogger(SpeakingGradeCompletedListener.class);
    private static final DeadLetterParking PARKING = new DeadLetterParking(SpeakingGradeCompletedMessagingConfig.QUEUE,
            SpeakingGradeCompletedMessagingConfig.DLX, SpeakingGradeCompletedMessagingConfig.DLQ, "x-learning-failure");

    private final ObjectMapper json;
    private final ApplySpeakingGradeUseCase apply;
    private final int maxAttempts;

    public SpeakingGradeCompletedListener(ObjectMapper json, ApplySpeakingGradeUseCase apply,
                                          @Value("${learning.grading-service.max-delivery-attempts:5}") int maxAttempts) {
        this.json = json;
        this.apply = apply;
        this.maxAttempts = maxAttempts;
    }

    @RabbitListener(queues = SpeakingGradeCompletedMessagingConfig.QUEUE, ackMode = "MANUAL",
            autoStartup = "${learning.grading-service.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        Answer answer;
        try {
            answer = answer(json.readValue(message.getBody(), SpeakingGradeCompletedV1.class));
        } catch (IOException | RuntimeException invalid) {
            PARKING.park(message, channel, "contract violation");
            return;
        }
        try {
            var outcome = apply.execute(answer);
            log.info("Speaking grading answer received: requestId={}, outcome={}", answer.requestId(), outcome);
            channel.basicAck(tag, false);
        } catch (RuntimeException failure) {
            int attempt = PARKING.previousFailures(message) + 1;
            log.warn("Speaking grading answer could not be recorded: requestId={}, attempt={}, errorType={}",
                    answer.requestId(), attempt, failure.getClass().getSimpleName());
            if (attempt >= maxAttempts) PARKING.park(message, channel, "delivery attempts exhausted");
            else channel.basicNack(tag, false, false);
        }
    }

    private static Answer answer(SpeakingGradeCompletedV1 event) {
        var data = event.data();
        if (data == null || data.requestId() == null
                || !SpeakingGradeCompletedV1.EVENT_TYPE.equals(event.eventType())) throw invalid();
        if (SpeakingGradeCompletedV1.FAILED.equals(data.status())) {
            return Answer.failed(data.requestId(), data.failureCode());
        }
        var grade = data.grade();
        if (!SpeakingGradeCompletedV1.GRADED.equals(data.status()) || grade == null || grade.display() == null
                || grade.signals() == null || grade.rubricCode() == null || grade.promptChecksum() == null
                || grade.promptVersion() == null) throw invalid();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("display", grade.display());
        result.put("signals", grade.signals());
        return new Answer(data.requestId(), new Grade(result, grade.overallBand(), grade.rubricCode(),
                grade.rubricVersion(), grade.promptChecksum(), grade.promptVersion()), null);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid Speaking grading answer");
    }
}
