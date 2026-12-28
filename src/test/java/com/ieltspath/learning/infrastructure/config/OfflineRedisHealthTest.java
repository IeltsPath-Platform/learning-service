package com.ieltspath.learning.infrastructure.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.autoconfigure.data.redis.RedisHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.data.redis.RedisReactiveHealthContributorAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import static org.assertj.core.api.Assertions.assertThat;

class OfflineRedisHealthTest {
    @Test
    void offlineContextDoesNotRequireRedisForItsHealthEndpoint() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.config.import=", "spring.cloud.config.enabled=false")
                .withConfiguration(AutoConfigurations.of(RedisAutoConfiguration.class,
                        RedisHealthContributorAutoConfiguration.class,
                        RedisReactiveHealthContributorAutoConfiguration.class))
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .hasSingleBean(RedisConnectionFactory.class)
                        .doesNotHaveBean("redisHealthContributor")
                        .doesNotHaveBean("redisReactiveHealthContributor"));
    }
}
