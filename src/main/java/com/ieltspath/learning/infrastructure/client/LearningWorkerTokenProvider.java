package com.ieltspath.learning.infrastructure.client;

import com.ieltspath.commonsecurity.jwt.ServiceTokenIssuer;
import org.springframework.stereotype.Component;

/**
 * Signs a short-lived, least-privilege internal token for the calls Learning makes when no learner's request is running: a
 * message consumer applying an event reads Content (rubrics, error types, the topic sequence), which only a gateway-signed
 * token may do. The token names Learning itself and the learner role; it carries no learner identity, and only reads that
 * need none use it.
 */
@Component
public class LearningWorkerTokenProvider {
    private static final String SERVICE = "learning-service";

    private final ServiceTokenIssuer issuer;

    public LearningWorkerTokenProvider(ServiceTokenIssuer issuer) {
        this.issuer = issuer;
    }

    public String token() {
        return issuer.token(SERVICE);
    }
}
