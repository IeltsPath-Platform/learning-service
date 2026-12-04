package com.ieltspath.learning.infrastructure.messaging;

import com.ieltspath.events.learning.LearningMessaging;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The exchange Learning publishes its events for other services on. It is declared here so a relay publish never meets a
 * missing exchange; the consumer declares its own queue and binds it, and until it has, the mandatory publish is returned and
 * the outbox keeps the event and tries again.
 */
@Configuration
public class LearningEventsMessagingConfig {
    @Bean
    TopicExchange learningEventsExchange() {
        return new TopicExchange(LearningMessaging.EXCHANGE, true, false);
    }
}
