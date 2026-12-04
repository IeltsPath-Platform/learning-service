package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.commonobservability.Correlation;
import com.ieltspath.commonobservability.OutboxTraceContext;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.ieltspath.events.assessment.SpeakingGradingCompletedV1;
import com.ieltspath.events.learning.AiResultReportResolvedV1;
import com.ieltspath.events.learning.LearningMessaging;
import com.ieltspath.learning.application.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.port.PlacementSpeakingJobStore.OutboxEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
import static org.mockito.Mockito.when;

/** Each kind of event of Learning's outbox leaves on its own exchange and routing key, with the broker's confirmation. */
class PlacementSpeakingOutboxRelayTest {
    private final PlacementSpeakingJobStore jobs = mock(PlacementSpeakingJobStore.class);
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final PlacementSpeakingOutboxRelay relay = new PlacementSpeakingOutboxRelay(jobs, rabbit, noTracing(),
            Duration.ofSeconds(1));

    @SuppressWarnings("unchecked")
    private static OutboxTraceContext noTracing() {
        return new OutboxTraceContext(mock(ObjectProvider.class), mock(ObjectProvider.class));
    }

    private static OutboxEvent event(String type, String payload) {
        return new OutboxEvent(UUID.randomUUID(), type, payload, Instant.parse("2026-12-02T09:00:00Z"), "corr-1", null);
    }

    private void brokerAnswers(boolean ack) {
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(ack, ack ? null : "refused"));
            return null;
        }).when(rabbit).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }

    @Test
    void theDecisionOnAReportLeavesOnTheLearningEventsExchangeWithItsVersionedKey() {
        OutboxEvent decision = event(AiResultReportResolvedV1.EVENT_TYPE, "{\"reportId\":\"r\"}");
        when(jobs.claimOutbox(50)).thenReturn(List.of(decision));
        brokerAnswers(true);

        relay.publishPending();

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(rabbit).send(eq("learning.events"), eq("AiResultReportResolved.v1"), sent.capture(),
                any(CorrelationData.class));
        assertThat(new String(sent.getValue().getBody(), StandardCharsets.UTF_8)).isEqualTo("{\"reportId\":\"r\"}");
        assertThat(sent.getValue().getMessageProperties().getMessageId()).isEqualTo(decision.id().toString());
        assertThat(sent.getValue().getMessageProperties().getType()).isEqualTo("AiResultReportResolved.v1");
        assertThat(sent.getValue().getMessageProperties().getHeaders()).containsEntry(Correlation.HEADER, "corr-1");
        verify(jobs).markPublished(decision.id());
    }

    @Test
    void gradeResultsStillLeaveOnTheAssessmentExchange() {
        OutboxEvent speaking = event(SpeakingGradingCompletedV1.EVENT_TYPE, "{}");
        OutboxEvent essay = event(EssayGradingCompletedV1.EVENT_TYPE, "{}");
        when(jobs.claimOutbox(50)).thenReturn(List.of(speaking, essay));
        brokerAnswers(true);

        relay.publishPending();

        verify(rabbit).send(eq(AssessmentMessaging.EXCHANGE), eq(AssessmentMessaging.SPEAKING_GRADING_COMPLETED_ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
        verify(rabbit).send(eq(AssessmentMessaging.EXCHANGE), eq(AssessmentMessaging.ESSAY_GRADING_COMPLETED_ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
        verify(jobs).markPublished(speaking.id());
        verify(jobs).markPublished(essay.id());
    }

    @Test
    void anEventTheBrokerRefusesStaysInTheOutboxForAnotherTry() {
        OutboxEvent decision = event(AiResultReportResolvedV1.EVENT_TYPE, "{}");
        when(jobs.claimOutbox(50)).thenReturn(List.of(decision));
        brokerAnswers(false);

        relay.publishPending();

        verify(jobs, never()).markPublished(any());
        verify(jobs).recordPublishFailure(eq(decision.id()), anyString());
    }

    @Test
    void anEventOfAnUnknownTypeIsNotSentAndIsRecordedAsFailed() {
        OutboxEvent unknown = event("Unknown.v1", "{}");
        when(jobs.claimOutbox(50)).thenReturn(List.of(unknown));

        relay.publishPending();

        verify(rabbit, never()).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        verify(jobs).recordPublishFailure(eq(unknown.id()), anyString());
        assertThatThrownBy(() -> PlacementSpeakingOutboxRelay.route("Unknown.v1"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theRoutesAreTheOnesCommonEventsNames() {
        assertThat(PlacementSpeakingOutboxRelay.route(AiResultReportResolvedV1.EVENT_TYPE))
                .isEqualTo(new PlacementSpeakingOutboxRelay.Route(LearningMessaging.EXCHANGE,
                        LearningMessaging.AI_RESULT_REPORT_RESOLVED_ROUTING_KEY));
    }
}
