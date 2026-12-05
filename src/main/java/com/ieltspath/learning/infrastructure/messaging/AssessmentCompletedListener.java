package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.learning.application.assessment.command.AssessmentResult;
import com.ieltspath.learning.application.assessment.usecase.ApplyAssessmentResultUseCase;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Applies each completed result and acknowledges only after the transaction committed. A transient failure is
 * rejected to the retry queue; a contract violation or the last allowed attempt is copied to the DLQ (with an
 * {@code x-learning-failure} header) before the original is acknowledged. Payloads are never logged.
 * It does not use {@code MessageRetry}: it acknowledges only after the database transaction has committed, so a transient
 * failure must be rejected back to the broker rather than republished by the listener.
 */
@Component
public class AssessmentCompletedListener {
    static final String FAILURE_HEADER = "x-learning-failure";
    private static final DeadLetterParking PARKING = new DeadLetterParking(
            AssessmentMessagingConfig.QUEUE, AssessmentMessagingConfig.DEAD_LETTER_EXCHANGE,
            AssessmentMessagingConfig.DEAD_LETTER_QUEUE, FAILURE_HEADER);
    private static final Logger log = LoggerFactory.getLogger(AssessmentCompletedListener.class);

    private final AssessmentCompletedParser parser;
    private final ApplyAssessmentResultUseCase apply;
    private final int maxDeliveryAttempts;

    public AssessmentCompletedListener(AssessmentCompletedParser parser, ApplyAssessmentResultUseCase apply,
                                       @Value("${learning.messaging.max-delivery-attempts:5}") int maxDeliveryAttempts) {
        this.parser = parser;
        this.apply = apply;
        this.maxDeliveryAttempts = maxDeliveryAttempts;
    }

    @RabbitListener(queues = AssessmentMessagingConfig.QUEUE, ackMode = "MANUAL",
            autoStartup = "${learning.messaging.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        String messageId = message.getMessageProperties().getMessageId();
        AssessmentResult result;
        try {
            result = parser.parse(message.getBody());
        } catch (AssessmentCompletedParser.ContractViolationException violation) {
            log.warn("Assessment event violates the contract: messageId={}, reason={}", messageId, violation.getMessage());
            PARKING.park(message, channel, "contract: " + violation.getMessage());
            return;
        }
        try {
            apply.execute(result);
            channel.basicAck(tag, false);
        } catch (RuntimeException failure) {
            int attempt = PARKING.previousFailures(message) + 1;
            log.warn("Assessment event failed: eventId={}, attempt={}, errorType={}",
                    result.eventId(), attempt, failure.getClass().getSimpleName());
            if (attempt >= maxDeliveryAttempts) {
                PARKING.park(message, channel, "exhausted after " + attempt + " attempts: " + failure.getClass().getSimpleName());
            } else {
                channel.basicNack(tag, false, false);
            }
        }
    }

}
