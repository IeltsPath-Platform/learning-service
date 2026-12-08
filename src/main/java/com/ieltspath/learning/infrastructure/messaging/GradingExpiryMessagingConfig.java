package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.events.assessment.AssessmentMessaging;
import com.ieltspath.events.assessment.GradingExpiryLearningTopology;
import com.ieltspath.events.messaging.MessageRetry;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topology of the queue that tells Learning an examiner review nobody graded was closed by Assessment, so the lesson block
 * it had finished is taken back. A refused message is dead-lettered; a failure that may pass is parked on the retry queue
 * and returns after the retry delay, up to the allowed number of retries.
 */
@Configuration
public class GradingExpiryMessagingConfig {
    public static final String QUEUE = GradingExpiryLearningTopology.QUEUE;
    public static final String CONTAINER_FACTORY = "gradingExpiryListenerContainerFactory";
    public static final String RETRY = "gradingExpiryRetry";

    /** Built by the shared helper, so it matches the declaration Assessment makes of the same queue. */
    @Bean
    Declarables gradingExpiryLearningTopology() {
        return GradingExpiryLearningTopology.declarables(AssessmentMessaging.EXCHANGE);
    }

    /** A refused message is dead-lettered, never put back on the queue where it would be redelivered at once. */
    @Bean(CONTAINER_FACTORY)
    SimpleRabbitListenerContainerFactory gradingExpiryListenerContainerFactory(ConnectionFactory connectionFactory) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setDefaultRequeueRejected(false);
        return factory;
    }

    @Bean(RETRY)
    MessageRetry gradingExpiryRetry(RabbitTemplate rabbitTemplate) {
        return new MessageRetry(rabbitTemplate, GradingExpiryLearningTopology.RETRY_QUEUE,
                GradingExpiryLearningTopology.MAX_RETRIES);
    }
}
