package com.ieltspath.learning.infrastructure.config;

import com.ieltspath.learning.infrastructure.client.RemoteCallGuard;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Wraps the clients of other services so a call made inside a transaction is counted, or fails in tests. */
@Configuration(proxyBeanMethods = false)
public class RemoteCallGuardConfig {
    @Bean
    public static BeanPostProcessor remoteCallGuard(Environment environment, ObjectProvider<MeterRegistry> metrics) {
        return new RemoteCallGuard(RemoteCallGuard.Mode.parse(environment.getProperty("learning.remote-call-guard")),
                metrics);
    }
}
