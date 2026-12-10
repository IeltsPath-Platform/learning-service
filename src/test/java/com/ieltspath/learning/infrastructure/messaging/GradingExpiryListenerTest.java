package com.ieltspath.learning.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.GradingExpiryV1;
import com.ieltspath.events.messaging.MessageRetry;
import com.ieltspath.learning.application.writing.usecase.CloseExaminerFallbackUseCase;
import com.ieltspath.learning.application.writing.usecase.RevokeExaminerReviewUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class GradingExpiryListenerTest {
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final RevokeExaminerReviewUseCase revocation = mock(RevokeExaminerReviewUseCase.class);
    private final MessageRetry retry = mock(MessageRetry.class);
    private final CloseExaminerFallbackUseCase fallback = mock(CloseExaminerFallbackUseCase.class);
    private final GradingExpiryListener listener = new GradingExpiryListener(mapper, revocation, fallback, retry);

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"WRITING", "SPEAKING"})
    void fallbackExpiryUsesItsJobIdentityAndDoesNotRevokeAChosenReview(String skill) throws Exception {
        var event = event(skill);
        org.mockito.Mockito.when(fallback.expire(event.learnerId(), event.submissionId(), event.gradingJobId(), skill)).thenReturn(true);
        listener.onGradingExpiry(message(event, AssessmentMessaging.GRADING_EXPIRY_ROUTING_KEY));
        verify(fallback).expire(event.learnerId(), event.submissionId(), event.gradingJobId(), skill);
        verifyNoInteractions(revocation, retry);
    }

    @Test
    void anExpiryWithoutJobIdentityIsDeadLettered() throws Exception {
        var event = mapper.valueToTree(event("WRITING"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) event).remove("gradingJobId");
        var properties = new MessageProperties();
        properties.setReceivedRoutingKey(AssessmentMessaging.GRADING_EXPIRY_ROUTING_KEY);
        var invalid = new Message(mapper.writeValueAsBytes(event), properties);
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.onGradingExpiry(invalid));
        verifyNoInteractions(fallback, revocation, retry);
    }

    private GradingExpiryV1 event(String skill) {
        return new GradingExpiryV1(UUID.randomUUID(), GradingExpiryV1.EVENT_TYPE, Instant.parse("2026-12-07T09:10:00Z"),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), skill);
    }

    private Message message(GradingExpiryV1 event, String routingKey) throws Exception {
        MessageProperties properties = new MessageProperties();
        properties.setReceivedRoutingKey(routingKey);
        return MessageBuilder.withBody(mapper.writeValueAsString(event).getBytes(StandardCharsets.UTF_8))
                .andProperties(properties).build();
    }

    @Test
    void aClosedWritingReviewTakesBackWhatItFinishedForTheLearnersEssay() throws Exception {
        var event = event("WRITING");

        listener.onGradingExpiry(message(event, AssessmentMessaging.GRADING_EXPIRY_ROUTING_KEY));

        verify(revocation).execute(event.learnerId(), event.submissionId());
    }

    @Test
    void aClosedSpeakingReviewIsAcknowledgedAndChangesNothingHere() throws Exception {
        listener.onGradingExpiry(message(event("SPEAKING"), AssessmentMessaging.GRADING_EXPIRY_ROUTING_KEY));

        verifyNoInteractions(revocation);
        verify(retry, never()).retryLater(any(), any());
    }

    @Test
    void aTemporaryFailureIsRetriedAndAnEventThatBreaksTheContractIsDeadLettered() throws Exception {
        var failure = new IllegalStateException("database down");
        doThrow(failure).when(revocation).execute(any(), any());
        var message = message(event("WRITING"), AssessmentMessaging.GRADING_EXPIRY_ROUTING_KEY);

        listener.onGradingExpiry(message);

        verify(retry).retryLater(message, failure);
        var wrongKey = message(event("WRITING"), "assessment.completed.v2");
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.onGradingExpiry(wrongKey));
        var unreadable = MessageBuilder.withBody("not json".getBytes(StandardCharsets.UTF_8)).build();
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.onGradingExpiry(unreadable));
        var noLearner = MessageBuilder.withBody(("{\"eventType\":\"" + GradingExpiryV1.EVENT_TYPE
                + "\",\"eventId\":\"" + UUID.randomUUID() + "\",\"skill\":\"WRITING\"}").getBytes(StandardCharsets.UTF_8))
                .andProperties(new MessageProperties()).build();
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> listener.onGradingExpiry(noLearner));
    }
}
