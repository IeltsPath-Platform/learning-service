package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.events.grading.GradingMessaging;
import com.ieltspath.learning.application.speaking.service.SpeakingGradingContractMapper;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The queue of the Speaking grades Learning asked for, its retry queue and its dead-letter queue. */
@Configuration
public class SpeakingGradeCompletedMessagingConfig {
    public static final String QUEUE = "learning.speaking-grading.completed.v1";
    public static final String RETRY_EXCHANGE = "learning.speaking-grading.retry";
    public static final String RETRY_QUEUE = "learning.speaking-grading.completed.v1.retry";
    public static final String DLX = "learning.speaking-grading.dlx";
    public static final String DLQ = "learning.speaking-grading.completed.v1.dlq";

    @Bean
    Declarables speakingGradeCompletedTopology(
            @Value("${learning.grading-service.retry-delay-ms:30000}") long retryDelay) {
        TopicExchange events = new TopicExchange(GradingMessaging.EXCHANGE, true, false);
        DirectExchange retry = new DirectExchange(RETRY_EXCHANGE, true, false);
        DirectExchange dead = new DirectExchange(DLX, true, false);
        Queue main = QueueBuilder.durable(QUEUE).deadLetterExchange(RETRY_EXCHANGE)
                .deadLetterRoutingKey(RETRY_QUEUE).build();
        Queue retryQueue = QueueBuilder.durable(RETRY_QUEUE).ttl((int) retryDelay).deadLetterExchange("")
                .deadLetterRoutingKey(QUEUE).build();
        Queue parked = QueueBuilder.durable(DLQ).build();
        return new Declarables(events, retry, dead, main, retryQueue, parked,
                BindingBuilder.bind(main).to(events)
                        .with(GradingMessaging.speakingCompletedRoutingKey(SpeakingGradingContractMapper.REQUESTER)),
                BindingBuilder.bind(retryQueue).to(retry).with(RETRY_QUEUE),
                BindingBuilder.bind(parked).to(dead).with(DLQ));
    }
}
