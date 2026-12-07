package com.ieltspath.learning.infrastructure.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ieltspath.commonresilience.CallKind;
import com.ieltspath.commonresilience.DownstreamRequestFactory;
import com.ieltspath.commonresilience.DownstreamUnavailableException;
import com.ieltspath.commonresilience.ResilientCall;
import com.ieltspath.commonsecurity.header.SecurityHeaders;
import com.ieltspath.learning.application.mockexam.exception.MockStartRefusedException;
import com.ieltspath.learning.application.mockexam.port.MockExamClient;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Calls Assessment with the caller's gateway bearer token. A 4xx answer other than 401 is a refusal that will not change. */
@Component
public class RestMockExamClient implements MockExamClient {
    private final RestClient assessment;
    private final ResilientCall resilientCall;

    @Autowired
    public RestMockExamClient(RestClient.Builder builder,
                              @Value("${learning.assessment.base-url:http://localhost:8083}") String baseUrl,
                              ResilientCall resilientCall) {
        this(builder.clone().requestFactory(DownstreamRequestFactory.create()).baseUrl(baseUrl).build(), resilientCall);
    }

    RestMockExamClient(RestClient assessment, ResilientCall resilientCall) {
        this.assessment = assessment;
        this.resilientCall = resilientCall;
    }

    @Override
    public Optional<UUID> openAttempt(UUID packageVersionId) {
        Eligibility eligibility = call(CallKind.READ, () -> assessment.get()
                .uri("/internal/assessments/mock-attempts/eligibility?packageVersionId={id}", packageVersionId)
                .headers(this::forward).retrieve().body(Eligibility.class));
        return Optional.ofNullable(eligibility.openAttemptId());
    }

    @Override
    public Start start(UUID requestId, UUID packageVersionId) {
        Started started = call(CallKind.IDEMPOTENT_WRITE, () -> assessment.post()
                .uri("/internal/assessments/mock-attempts").headers(this::forward)
                .body(Map.of("requestId", requestId, "packageVersionId", packageVersionId))
                .retrieve().body(Started.class));
        if (started.attempt() == null || started.attempt().id() == null || started.outcome() == null) throw unavailable();
        return new Start(started.attempt().id(), started.outcome());
    }

    private <T> T call(CallKind kind, Supplier<T> request) {
        try {
            T body = resilientCall.call("assessment", kind, request);
            if (body == null) throw unavailable();
            return body;
        } catch (DownstreamUnavailableException exception) {
            throw unavailable();
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status >= 400 && status < 500 && status != 401 && status != 408) throw refusal(status, exception);
            throw unavailable();
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    private static MockStartRefusedException refusal(int status, RestClientResponseException exception) {
        ErrorBody body = null;
        try {
            body = exception.getResponseBodyAs(ErrorBody.class);
        } catch (RuntimeException unreadable) {
            // The status alone is enough to refuse.
        }
        String code = body == null || body.code() == null ? "MOCK_START_REFUSED" : body.code();
        String message = body == null || body.message() == null || body.message().isBlank()
                ? "Không thể bắt đầu bài thi thử lúc này." : body.message();
        return new MockStartRefusedException(status, code, message);
    }

    private void forward(HttpHeaders headers) {
        headers.setBearerAuth(GatewayRequestHeaders.bearerToken().orElseThrow(
                () -> new LearningRequestException(401, "UNAUTHORIZED", "Yêu cầu cần có phiên đăng nhập hợp lệ.")));
        headers.set(SecurityHeaders.CORRELATION_ID, GatewayRequestHeaders.correlationId());
    }

    private static LearningRequestException unavailable() {
        return new LearningRequestException(503, "MOCK_EXAM_UNAVAILABLE",
                "Dịch vụ thi thử tạm thời không khả dụng. Vui lòng thử lại sau.");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Eligibility(UUID openAttemptId) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Started(Outcome outcome, Attempt attempt) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Attempt(UUID id) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ErrorBody(String code, String message) {}
}