package com.ieltspath.learning.infrastructure.client;

import com.ieltspath.commonresilience.ResilientCall;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RestPlacementAttemptClientTest {
    private static final String URL = "http://assessment/api/assessments/attempts/placement/current";
    private final RestClient.Builder builder = RestClient.builder().baseUrl("http://assessment");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final RestPlacementAttemptClient client =
            new RestPlacementAttemptClient(builder.build(), ResilientCall.isolatedDefault());

    @Test
    void readsTheLatestAttemptAndTreatsNoContentAsNone() {
        UUID version = UUID.randomUUID();
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"id":"%s","packageVersionId":"%s","status":"SUBMITTED","submittedAt":"2026-12-14T09:00:00Z","rowVersion":2}
                """.formatted(UUID.randomUUID(), version), MediaType.APPLICATION_JSON));
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NO_CONTENT));

        assertThat(client.latest()).hasValueSatisfying(attempt -> {
            assertThat(attempt.packageVersionId()).isEqualTo(version);
            assertThat(attempt.status()).isEqualTo("SUBMITTED");
            assertThat(attempt.submittedAt()).isEqualTo(Instant.parse("2026-12-14T09:00:00Z"));
        });
        assertThat(client.latest()).isEmpty();
    }

    @Test
    void anAssessmentFailureIsAnUnavailableError() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(client::latest).isInstanceOfSatisfying(LearningRequestException.class,
                error -> assertThat(error.getStatus()).isEqualTo(503));
    }
}
