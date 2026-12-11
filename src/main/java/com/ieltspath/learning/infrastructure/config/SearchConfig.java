package com.ieltspath.learning.infrastructure.config;
import com.ieltspath.search.CursorCodec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Clock;
import java.time.Duration;
@Configuration
public class SearchConfig {
    @Bean public CursorCodec searchCursorCodec(
            @Value("${app.search.cursor-secret:${app.auth.internal-jwt-secret}}") String secret,
            @Value("${app.search.cursor-ttl:PT30M}") Duration ttl) {
        return CursorCodec.fromSecret(secret, "learning", Clock.systemUTC(), ttl);
    }
}
