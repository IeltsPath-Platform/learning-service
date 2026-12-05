package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.commonobservability.Correlation;
import com.ieltspath.commonobservability.OutboxTraceContext;
import com.ieltspath.learning.application.writing.port.EssayGradingJobStore;
import com.ieltspath.events.messaging.DeadLetterParking;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.HashSet;
import java.util.UUID;

/** Validates and persists each request before acknowledging it; duplicate events are harmless. */
@Component
public class EssayGradingRequestedListener {
    private static final Logger log = LoggerFactory.getLogger(EssayGradingRequestedListener.class);
    private static final String FAILURE_HEADER = "x-learning-failure";
    private static final DeadLetterParking PARKING = new DeadLetterParking(
            EssayGradingRequestedMessagingConfig.QUEUE, EssayGradingRequestedMessagingConfig.DLX,
            EssayGradingRequestedMessagingConfig.DLQ, FAILURE_HEADER);
    private final ObjectMapper json;
    private final EssayGradingJobStore jobs;
    private final OutboxTraceContext traceContext;
    private final int maxAttempts;
    private com.ieltspath.learning.domain.shared.repository.DeletedUserRepository deletedUsers;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDeletedUsers(com.ieltspath.learning.domain.shared.repository.DeletedUserRepository deletedUsers) {
        this.deletedUsers = deletedUsers;
    }

    public EssayGradingRequestedListener(ObjectMapper json, EssayGradingJobStore jobs,
                                              OutboxTraceContext traceContext,
                                              @Value("${learning.essay-grading.max-delivery-attempts:5}") int maxAttempts) {
        this.json=json; this.jobs=jobs; this.traceContext=traceContext; this.maxAttempts=maxAttempts;
    }

    @RabbitListener(queues=EssayGradingRequestedMessagingConfig.QUEUE,ackMode="MANUAL",
            autoStartup="${learning.essay-grading.consumer-enabled:true}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long tag=message.getMessageProperties().getDeliveryTag();
        EssayGradingRequestedV1 event;
        try {
            event=json.readValue(message.getBody(),EssayGradingRequestedV1.class);
            validate(event);
        } catch(Exception invalid) { PARKING.park(message, channel,"contract violation"); return; }
        try {
            if (deletedUsers != null && deletedUsers.isDeleted(event.data().userId())) {
                channel.basicAck(tag, false);
                return;
            }
            String payload=json.writeValueAsString(event);
            Object correlation=message.getMessageProperties().getHeaders().get(Correlation.HEADER);
            String correlationId=correlation instanceof String value ? value : null;
            String trace=traceContext.capture();
            jobs.enqueue(event.eventId(),event.data().attemptId(),event.data().userId(),payload,correlationId,trace);
            channel.basicAck(tag,false);
        } catch(Exception failure) {
            int attempt=PARKING.previousFailures(message)+1;
            log.warn("Essay grading request could not be stored: eventId={}, attempt={}, errorType={}",
                    event.eventId(),attempt,failure.getClass().getSimpleName());
            if(attempt>=maxAttempts) PARKING.park(message, channel,"delivery attempts exhausted");
            else channel.basicNack(tag,false,false);
        }
    }

    private static void validate(EssayGradingRequestedV1 event) {
        if(event.eventId()==null || !EssayGradingRequestedV1.EVENT_TYPE.equals(event.eventType()) || event.data()==null
                || event.data().attemptId()==null || event.data().userId()==null || event.data().items()==null || event.data().items().isEmpty())
            throw new IllegalArgumentException("invalid event");
        var ids=new HashSet<UUID>();
        for(var item:event.data().items()) {
            if(item==null || item.attemptItemId()==null || !ids.add(item.attemptItemId()) || item.stem()==null
                    || item.task()==null || item.essayText()==null || item.essayText().isBlank())
                throw new IllegalArgumentException("invalid item");
        }
    }

}
