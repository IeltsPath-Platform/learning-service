package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.events.messaging.MessageRetry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.gamification.service.RewardGrantService;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.QueryTimeoutException;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PointsGrantSettledListenerTest {
    private final RewardGrantService grants = mock(RewardGrantService.class);
    private final RabbitTemplate rabbit = confirmingBroker();
    private final MessageRetry retry = new MessageRetry(rabbit, RewardGrantMessagingConfig.SETTLED_RETRY_QUEUE, 2);
    private final PointsGrantSettledListener listener =
            new PointsGrantSettledListener(grants, new ObjectMapper(), retry);

    private static Message body(String json) {
        return MessageBuilder.withBody(json.getBytes(StandardCharsets.UTF_8)).build();
    }

    @Test
    void aGrantedAnswerIsRecorded() {
        UUID id = UUID.randomUUID();

        listener.onSettled(body("{\"grantId\":\"" + id + "\",\"status\":\"GRANTED\",\"error\":null}"));

        verify(grants).settle(id, "GRANTED", null);
    }

    @Test
    void aFailedAnswerKeepsItsError() {
        UUID id = UUID.randomUUID();

        listener.onSettled(body("{\"grantId\":\"" + id + "\",\"status\":\"FAILED\",\"error\":\"INVALID_PAYLOAD\"}"));

        verify(grants).settle(id, "FAILED", "INVALID_PAYLOAD");
    }

    @Test
    void anUnreadableMessageIsRefusedNotRequeued() {
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.onSettled(body("not json")));
        assertThrows(AmqpRejectAndDontRequeueException.class,
                () -> listener.onSettled(body("{\"grantId\":\"nope\",\"status\":\"GRANTED\"}")));
        verifyNoInteractions(grants, rabbit);
    }

    @Test
    void aFailureToRecordIsParkedOnTheRetryQueueUntilTheRetriesRunOut() {
        UUID id = UUID.randomUUID();
        when(grants.settle(id, "GRANTED", null)).thenThrow(new QueryTimeoutException("database busy"));
        Message message = body("{\"grantId\":\"" + id + "\",\"status\":\"GRANTED\",\"error\":null}");

        listener.onSettled(message);
        listener.onSettled(message);

        verify(rabbit, org.mockito.Mockito.times(2))
                .send(eq(""), eq(RewardGrantMessagingConfig.SETTLED_RETRY_QUEUE), eq(message), org.mockito.ArgumentMatchers.any(org.springframework.amqp.rabbit.connection.CorrelationData.class));
        assertEquals(2, MessageRetry.retries(message));
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.onSettled(message));
    }

    /** A broker that confirms every retry copy, as a real one does. */
    private static RabbitTemplate confirmingBroker() {
        RabbitTemplate template = mock(RabbitTemplate.class);
        org.mockito.Mockito.doAnswer(call -> {
            org.springframework.amqp.rabbit.connection.CorrelationData correlation = call.getArgument(3);
            correlation.getFuture().complete(new org.springframework.amqp.rabbit.connection.CorrelationData.Confirm(true, null));
            return null;
        }).when(template).send(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(org.springframework.amqp.core.Message.class),
                org.mockito.ArgumentMatchers.any(org.springframework.amqp.rabbit.connection.CorrelationData.class));
        return template;
    }
}
