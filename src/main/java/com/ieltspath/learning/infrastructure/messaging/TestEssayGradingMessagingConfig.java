package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.events.grading.GradingMessaging;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The queue of the essays Assessment sends to grading-service and of their answers, its retry queue and its dead-letter
 * queue. Both come through one queue, so an essay is normally stored before its answer is read.
 */
@Configuration
public class TestEssayGradingMessagingConfig {
    /** The name Assessment asks grading-service under; it ends the routing key of the answers. */
    static final String REQUESTER = "assessment";
    public static final String QUEUE = "learning.test-essay-grading.v1";
    public static final String RETRY_EXCHANGE = "learning.test-essay-grading.retry";
    public static final String RETRY_QUEUE = "learning.test-essay-grading.v1.retry";
    public static final String DLX = "learning.test-essay-grading.dlx";
    public static final String DLQ = "learning.test-essay-grading.v1.dlq";

    @Bean
    Declarables testEssayGradingTopology(@Value("${learning.grading-service.retry-delay-ms:30000}") long retryDelay) {
        TopicExchange events = new TopicExchange(GradingMessaging.EXCHANGE, true, false);
        DirectExchange retry = new DirectExchange(RETRY_EXCHANGE, true, false);
        DirectExchange dead = new DirectExchange(DLX, true, false);
        Queue main = QueueBuilder.durable(QUEUE).deadLetterExchange(RETRY_EXCHANGE)
                .deadLetterRoutingKey(RETRY_QUEUE).build();
        Queue retryQueue = QueueBuilder.durable(RETRY_QUEUE).ttl((int) retryDelay).deadLetterExchange("")
                .deadLetterRoutingKey(QUEUE).build();
        Queue parked = QueueBuilder.durable(DLQ).build();
        return new Declarables(events, retry, dead, main, retryQueue, parked,
                BindingBuilder.bind(main).to(events).with(GradingMessaging.WRITING_REQUESTED_ROUTING_KEY),
                BindingBuilder.bind(main).to(events).with(GradingMessaging.writingCompletedRoutingKey(REQUESTER)),
                BindingBuilder.bind(retryQueue).to(retry).with(RETRY_QUEUE),
                BindingBuilder.bind(parked).to(dead).with(DLQ));
    }
}
