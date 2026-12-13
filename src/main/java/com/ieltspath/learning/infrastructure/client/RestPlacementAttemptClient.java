package com.ieltspath.learning.infrastructure.client;

import com.ieltspath.commonresilience.CallKind;
import com.ieltspath.commonresilience.DownstreamRequestFactory;
import com.ieltspath.commonresilience.DownstreamUnavailableException;
import com.ieltspath.commonresilience.ResilientCall;
import com.ieltspath.commonsecurity.header.SecurityHeaders;
import com.ieltspath.learning.application.assessment.port.PlacementAttempts;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.Optional;

/** Reads the learner's latest placement attempt from the Assessment Service with the caller's token. */
@Component
public class RestPlacementAttemptClient implements PlacementAttempts {
    private static final Logger log = LoggerFactory.getLogger(RestPlacementAttemptClient.class);

    private final RestClient restClient;
    private final ResilientCall resilientCall;

    @Autowired
    public RestPlacementAttemptClient(RestClient.Builder builder,
            @Value("${learning.assessment.base-url:http://localhost:8083}") String assessmentBaseUrl,
            ResilientCall resilientCall) {
        this(builder.requestFactory(DownstreamRequestFactory.create(Duration.ofSeconds(3)))
                .baseUrl(assessmentBaseUrl).build(), resilientCall);
    }

    RestPlacementAttemptClient(RestClient restClient, ResilientCall resilientCall) {
        this.restClient = restClient;
        this.resilientCall = resilientCall;
    }

    @Override
    public Optional<Attempt> latest() {
        try {
            // 204 without a body when the learner never started a placement test.
            return Optional.ofNullable(resilientCall.call("assessment", CallKind.READ, () -> restClient.get()
                    .uri("/api/assessments/attempts/placement/current")
                    .headers((HttpHeaders headers) -> {
                        GatewayRequestHeaders.bearerToken().ifPresent(headers::setBearerAuth);
                        headers.set(SecurityHeaders.CORRELATION_ID, GatewayRequestHeaders.correlationId());
                    }).retrieve().body(Attempt.class)));
        } catch (DownstreamUnavailableException | RestClientException failure) {
            log.warn("Placement attempt unavailable from the Assessment Service: errorType={}",
                    failure.getClass().getSimpleName());
            throw new LearningRequestException(503, "ASSESSMENT_UNAVAILABLE",
                    "Chưa kiểm tra được bài kiểm tra đầu vào của bạn. Vui lòng thử lại sau.");
        }
    }
}
