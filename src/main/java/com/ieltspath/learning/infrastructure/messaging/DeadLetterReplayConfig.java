package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.events.assessment.GradingExpiryLearningTopology;
import com.ieltspath.events.assessment.HumanReviewCompletedTopology;
import com.ieltspath.events.messaging.DeadLetterReplayer;
import com.ieltspath.events.messaging.DeadLetterRoute;
import com.ieltspath.commonobservability.DeadLetterMeterBinder;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.stream.Collectors;

/** The dead-letter queues Learning consumes from, and the queues their messages go back to when an operator replays them. */
@Configuration
public class DeadLetterReplayConfig {

    @Bean
    DeadLetterReplayer learningDeadLetterReplayer(ConnectionFactory connectionFactory, AmqpAdmin amqpAdmin) {
        return new DeadLetterReplayer(connectionFactory, amqpAdmin, List.of(
                DeadLetterRoute.toQueue(RewardGrantMessagingConfig.SETTLED_DLQ, RewardGrantMessagingConfig.SETTLED_QUEUE),
                DeadLetterRoute.toQueue(AssessmentMessagingConfig.DEAD_LETTER_QUEUE, AssessmentMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(HumanReviewCompletedTopology.DLQ, HumanReviewCompletedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(GradingExpiryLearningTopology.DLQ, GradingExpiryMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(EssayGradingRequestedMessagingConfig.DLQ, EssayGradingRequestedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(WritingGradingCompletedMessagingConfig.DLQ, WritingGradingCompletedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(TestEssayGradingMessagingConfig.DLQ, TestEssayGradingMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(SpeakingGradeCompletedMessagingConfig.DLQ, SpeakingGradeCompletedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(TestSpeakingGradingMessagingConfig.DLQ, TestSpeakingGradingMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(PlacementSpeakingRequestedMessagingConfig.DLQ, PlacementSpeakingRequestedMessagingConfig.QUEUE),
                DeadLetterRoute.toQueue(UserDeletionMessagingConfig.DEAD_LETTER_QUEUE, UserDeletionMessagingConfig.QUEUE)));    }

    @Bean
    MeterBinder learningDeadLetterMetrics(DeadLetterReplayer replayer) {
        return new DeadLetterMeterBinder(replayer.routes().stream().map(DeadLetterRoute::deadLetterQueue).toList(),
                () -> replayer.counts().stream().collect(Collectors.toMap(
                        count -> count.deadLetterQueue(), count -> count.messages(), (left, right) -> right)));
    }
}
