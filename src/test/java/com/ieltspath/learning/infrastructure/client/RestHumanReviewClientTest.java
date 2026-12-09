package com.ieltspath.learning.infrastructure.client;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.writing.port.HumanReviewClient.ChecklistItem;
import com.ieltspath.learning.application.writing.port.HumanReviewClient.ChecklistMark;
import com.ieltspath.learning.application.writing.port.HumanReviewClient.CreateReview;
import com.ieltspath.learning.application.writing.port.HumanReviewClient.PromptImage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RestHumanReviewClientTest {
    private final UUID examiner = UUID.randomUUID();
    private MockRestServiceServer server;
    private RestHumanReviewClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder assessment = RestClient.builder().baseUrl("http://assessment");
        server = MockRestServiceServer.bindTo(assessment).build();
        client = new RestHumanReviewClient(RestClient.builder().baseUrl("http://access").build(), assessment.build());
        Jwt jwt = Jwt.withTokenValue("learner-token").header("alg", "HS256").subject("learner").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, java.util.List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private CreateReview request() {
        return request(java.util.List.of());
    }

    private CreateReview request(java.util.List<PromptImage> images) {
        return new CreateReview(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "LESSON", "TASK_2", "stem",
                images, "essay", "IELTS_WRITING", 1, examiner);
    }

    @Test
    void theChartOfTheTaskTravelsWithThePromptSoTheExaminerSeesWhatTheLearnerSaw() {
        UUID review = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews"))
                .andExpect(jsonPath("$.promptSnapshot.stem").value("stem"))
                .andExpect(jsonPath("$.promptSnapshot.images[0].url").value("https://cdn/chart.png"))
                .andExpect(jsonPath("$.promptSnapshot.images[0].altText").value("Bar chart"))
                .andExpect(jsonPath("$.promptSnapshot.images[1].url").value("https://cdn/map.png"))
                .andExpect(jsonPath("$.promptSnapshot.images[1].altText").doesNotExist())
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\"}", MediaType.APPLICATION_JSON));

        client.createReview(request(java.util.List.of(new PromptImage("https://cdn/chart.png", "Bar chart"),
                new PromptImage("https://cdn/map.png", null))));
        server.verify();
    }

    @Test
    void aPromptWithoutImagesKeepsTheSnapshotAsItWas() {
        UUID review = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews"))
                .andExpect(jsonPath("$.promptSnapshot.stem").value("stem"))
                .andExpect(jsonPath("$.promptSnapshot.images").doesNotExist())
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\"}", MediaType.APPLICATION_JSON));

        client.createReview(request());
        server.verify();
    }

    @Test
    void aShortWritingReviewSendsItsChecklistAndNoRubric() {
        UUID review = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews"))
                .andExpect(jsonPath("$.task").value("SHORT"))
                .andExpect(jsonPath("$.rubric").doesNotExist())
                .andExpect(jsonPath("$.promptSnapshot.stem").value("stem"))
                .andExpect(jsonPath("$.promptSnapshot.checklist.length()").value(2))
                .andExpect(jsonPath("$.promptSnapshot.checklist[0].code").value("OV_TREND"))
                .andExpect(jsonPath("$.promptSnapshot.checklist[0].criterion").value("States the trend"))
                .andExpect(jsonPath("$.promptSnapshot.checklist[1].code").value("DATA_FIG"))
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\"}", MediaType.APPLICATION_JSON));

        assertEquals(review, client.createReview(new CreateReview(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "LESSON", "SHORT", "stem", java.util.List.of(), "essay", null, null, examiner,
                java.util.List.of(new ChecklistItem("OV_TREND", "States the trend"),
                        new ChecklistItem("DATA_FIG", "Quotes a figure")))));
        server.verify();
    }

    @Test
    void aRubricReviewLeavesTheChecklistOut() {
        UUID review = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews"))
                .andExpect(jsonPath("$.rubric.code").value("IELTS_WRITING"))
                .andExpect(jsonPath("$.promptSnapshot.checklist").doesNotExist())
                .andExpect(jsonPath("$.promptSnapshot.taskPoints").doesNotExist())
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\"}", MediaType.APPLICATION_JSON));

        client.createReview(request());
        server.verify();
    }

    @Test
    void longQuestionPointsTravelWithTheRubricAndReturnWithTheirFrozenWording() {
        UUID review = UUID.randomUUID(), point = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews"))
                .andExpect(jsonPath("$.rubric.code").value("IELTS_WRITING"))
                .andExpect(jsonPath("$.promptSnapshot.checklist").doesNotExist())
                .andExpect(jsonPath("$.promptSnapshot.taskPoints[0].code").value(point.toString()))
                .andExpect(jsonPath("$.promptSnapshot.taskPoints[0].criterion").value("Position: state a clear view"))
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews/" + review))
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\",\"status\":\"DONE\",\"band\":6.5,"
                        + "\"taskPoints\":[{\"code\":\"" + point + "\",\"judgment\":\"FAIL\",\"criterion\":\"Position: state a clear view\"}]}", MediaType.APPLICATION_JSON));
        client.createReview(new CreateReview(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "LESSON",
                "TASK_2", "stem", java.util.List.of(), "essay", "IELTS_WRITING", 1, examiner, java.util.List.of(),
                java.util.List.of(new ChecklistItem(point.toString(), "Position: state a clear view"))));
        var result = client.fetchReview(review, UUID.randomUUID());
        assertEquals("FAIL", result.taskPoints().getFirst().judgment());
        assertEquals("Position: state a clear view", result.taskPoints().getFirst().criterion());
        assertEquals(new java.math.BigDecimal("6.5"), result.band());
        server.verify();
    }

    @Test
    void theChecklistJudgmentsOfAShortReviewAreReadBack() {
        UUID review = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews/" + review))
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\",\"status\":\"DONE\",\"errorCodes\":[],"
                        + "\"checklist\":[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"},"
                        + "{\"code\":\"DATA_FIG\",\"judgment\":\"FAIL\"}]}", MediaType.APPLICATION_JSON));

        var read = client.fetchReview(review, UUID.randomUUID());

        assertEquals(java.util.List.of(new ChecklistMark("OV_TREND", "PASS"), new ChecklistMark("DATA_FIG", "FAIL")),
                read.checklist());
        assertEquals(null, read.band());
        server.verify();
    }

    @Test
    void theChosenExaminerIsSentWithTheEssay() {
        UUID review = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.examinerId").value(examiner.toString()))
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\"}", MediaType.APPLICATION_JSON));

        assertEquals(review, client.createReview(request()));
        server.verify();
    }

    @Test
    void anExaminerAssessmentRefusesIsReportedAsUnavailableSoTheLearnerCanChooseAnother() {
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews"))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":409,\"message\":\"full\",\"details\":{\"reason\":\"FULL\"},"
                                + "\"code\":\"EXAMINER_UNAVAILABLE\"}"));

        var refused = assertThrows(LearningRequestException.class, () -> client.createReview(request()));

        assertEquals(409, refused.getStatus());
        assertEquals("EXAMINER_UNAVAILABLE", refused.getCode());
    }

    @Test
    void anyOtherConflictStaysAGradingConflict() {
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews"))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":409,\"message\":\"x\"}"));

        assertEquals("HUMAN_GRADING_CONFLICT",
                assertThrows(LearningRequestException.class, () -> client.createReview(request())).getCode());
    }

    @Test
    void cancellingASendsOnlyTheReviewIdAndReadsBackTheCancelledReview() {
        UUID review = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews/" + review + "/cancel"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"reviewSubmissionId\":\"" + review + "\",\"status\":\"CANCELLED\"}", MediaType.APPLICATION_JSON));

        assertEquals("CANCELLED", client.cancelReview(review).status());
        server.verify();
    }

    @Test
    void aCancelAssessmentRefusesBecauseAChangeIsLeftOrItIsNotLateIsNotAGradingConflict() {
        UUID review = UUID.randomUUID();
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews/" + review + "/cancel"))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":409,\"message\":\"x\",\"code\":\"GRADING_CANCEL_NOT_ALLOWED\"}"));

        var refused = assertThrows(LearningRequestException.class, () -> client.cancelReview(review));

        assertEquals(409, refused.getStatus());
        assertEquals("REVIEW_CANCEL_NOT_ALLOWED", refused.getCode());
    }

    @Test
    void anUnreadableConflictBodyIsStillAGradingConflict() {
        server.expect(requestTo("http://assessment/internal/assessments/human-reviews"))
                .andRespond(withStatus(HttpStatus.CONFLICT).body("not json"));

        assertEquals("HUMAN_GRADING_CONFLICT",
                assertThrows(LearningRequestException.class, () -> client.createReview(request())).getCode());
    }
}
