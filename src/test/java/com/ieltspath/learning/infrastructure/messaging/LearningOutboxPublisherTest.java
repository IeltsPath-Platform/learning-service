package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.commonobservability.Correlation;
import com.ieltspath.commonoutbox.OutboxPublisher;
import com.ieltspath.commonoutbox.OutboxRecord;
import com.ieltspath.commonoutbox.UnpublishableEventException;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.ieltspath.events.assessment.SpeakingGradingCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import com.ieltspath.events.learning.AiResultReportCreatedV1;
import com.ieltspath.events.learning.AiResultReportResolvedV1;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Each kind of event of Learning's outbox leaves on its own exchange and routing key, with the broker's confirmation. */
class LearningOutboxPublisherTest {
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final OutboxPublisher publisher = new LearningOutboxConfig().learningOutboxPublisher(rabbit, Duration.ofSeconds(1));

    private void brokerAnswers() {
        doAnswer(invocation -> {
            invocation.<CorrelationData>getArgument(3).getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }

    private static OutboxRecord event(String type, String payload) {
        return new OutboxRecord(UUID.randomUUID(), type, payload, Instant.parse("2026-12-02T09:00:00Z"), 0, "corr-1", null,
                Map.of());
    }

    @Test
    void theDecisionOnAReportLeavesOnTheLearningEventsExchangeWithItsVersionedKey() {
        brokerAnswers();
        OutboxRecord decision = event(AiResultReportResolvedV1.EVENT_TYPE, "{\"reportId\":\"r\"}");

        publisher.publish(decision);

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(eq("learning.events"), eq("AiResultReportResolved.v1"), sent.capture(), any(CorrelationData.class));
        assertThat(new String(sent.getValue().getBody(), StandardCharsets.UTF_8)).isEqualTo("{\"reportId\":\"r\"}");
        assertThat(sent.getValue().getMessageProperties().getMessageId()).isEqualTo(decision.id().toString());
        assertThat(sent.getValue().getMessageProperties().getType()).isEqualTo("AiResultReportResolved.v1");
        assertThat(sent.getValue().getMessageProperties().getHeaders()).containsEntry(Correlation.HEADER, "corr-1");
    }

    @Test
    void aNewReportLeavesOnTheLearningEventsExchange() {
        brokerAnswers();

        publisher.publish(event(AiResultReportCreatedV1.EVENT_TYPE, "{}"));

        verify(rabbit).send(eq("learning.events"), eq("AiResultReportCreated.v1"), any(Message.class), any(CorrelationData.class));
    }

    @Test
    void gradeResultsLeaveOnTheAssessmentExchange() {
        brokerAnswers();

        publisher.publish(event(SpeakingGradingCompletedV1.EVENT_TYPE, "{}"));
        publisher.publish(event(EssayGradingCompletedV1.EVENT_TYPE, "{}"));

        verify(rabbit).send(eq(AssessmentMessaging.EXCHANGE), eq(AssessmentMessaging.SPEAKING_GRADING_COMPLETED_ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
        verify(rabbit).send(eq(AssessmentMessaging.EXCHANGE), eq(AssessmentMessaging.ESSAY_GRADING_COMPLETED_ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
    }

    @Test
    void workForGradingServiceLeavesOnItsExchange() {
        brokerAnswers();

        publisher.publish(event(WritingGradingRequestedV1.EVENT_TYPE, "{}"));
        publisher.publish(event(SpeakingGradeRequestedV1.EVENT_TYPE, "{}"));

        verify(rabbit).send(eq("grading.events"), eq("grading.writing-requested.v1"), any(Message.class),
                any(CorrelationData.class));
        verify(rabbit).send(eq("grading.events"), eq("grading.speaking-requested.v1"), any(Message.class),
                any(CorrelationData.class));
    }

    @Test
    void anUnknownEventTypeIsFailedAtOnceInsteadOfBeingRetriedForever() {
        assertThatThrownBy(() -> publisher.publish(event("Mystery.v1", "{}"))).isInstanceOf(UnpublishableEventException.class);
        verify(rabbit, never()).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }
}
