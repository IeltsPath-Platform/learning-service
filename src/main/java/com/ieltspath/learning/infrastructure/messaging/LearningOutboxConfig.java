package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.commonoutbox.AmqpOutboxPublisher;
import com.ieltspath.commonoutbox.JdbcOutboxStore;
import com.ieltspath.commonoutbox.OutboxPublisher;
import com.ieltspath.commonoutbox.OutboxStore;
import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.ieltspath.events.assessment.SpeakingGradingCompletedV1;
import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import com.ieltspath.events.learning.AiResultReportCreatedV1;
import com.ieltspath.events.learning.AiResultReportResolvedV1;
import com.ieltspath.events.learning.LearningMessaging;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;

/**
 * What learning-service tells the shared outbox relay about {@code placement_speaking_outbox}: where each kind of event
 * leaves. Grade results go to Assessment, essays and Speaking to be graded go to grading-service, and a new or decided AI result
 * report goes to Notification. The table carries more than Speaking results; its name is kept.
 */
@Configuration
class LearningOutboxConfig {
    @Bean
    OutboxStore learningOutboxStore(JdbcTemplate jdbc) {
        return new JdbcOutboxStore(jdbc, "placement_speaking_outbox");
    }

    @Bean
    OutboxPublisher learningOutboxPublisher(RabbitTemplate rabbit,
                                            @Value("${app.outbox.relay.confirm-timeout:PT5S}") Duration confirmTimeout) {
        return new AmqpOutboxPublisher(rabbit, event -> route(event.eventType()), confirmTimeout);
    }

    /** The route of an event type, or null when Learning does not send it. */
    static AmqpOutboxPublisher.Route route(String eventType) {
        if (SpeakingGradingCompletedV1.EVENT_TYPE.equals(eventType)) {
            return new AmqpOutboxPublisher.Route(AssessmentMessaging.EXCHANGE,
                    AssessmentMessaging.SPEAKING_GRADING_COMPLETED_ROUTING_KEY, eventType);
        }
        if (EssayGradingCompletedV1.EVENT_TYPE.equals(eventType)) {
            return new AmqpOutboxPublisher.Route(AssessmentMessaging.EXCHANGE,
                    AssessmentMessaging.ESSAY_GRADING_COMPLETED_ROUTING_KEY, eventType);
        }
        if (WritingGradingRequestedV1.EVENT_TYPE.equals(eventType)) {
            return new AmqpOutboxPublisher.Route(GradingMessaging.EXCHANGE,
                    GradingMessaging.WRITING_REQUESTED_ROUTING_KEY, eventType);
        }
        if (SpeakingGradeRequestedV1.EVENT_TYPE.equals(eventType)) {
            return new AmqpOutboxPublisher.Route(GradingMessaging.EXCHANGE,
                    GradingMessaging.SPEAKING_REQUESTED_ROUTING_KEY, eventType);
        }
        if (AiResultReportResolvedV1.EVENT_TYPE.equals(eventType)) {
            return new AmqpOutboxPublisher.Route(LearningMessaging.EXCHANGE,
                    LearningMessaging.AI_RESULT_REPORT_RESOLVED_ROUTING_KEY, eventType);
        }
        if (AiResultReportCreatedV1.EVENT_TYPE.equals(eventType)) {
            return new AmqpOutboxPublisher.Route(LearningMessaging.EXCHANGE,
                    LearningMessaging.AI_RESULT_REPORT_CREATED_ROUTING_KEY, eventType);
        }
        return null;
    }
}
