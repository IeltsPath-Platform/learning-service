package com.ieltspath.learning.infrastructure.client;

import com.ieltspath.commonsecurity.header.SecurityHeaders;
import com.ieltspath.commonresilience.DownstreamRequestFactory;
import com.ieltspath.commonresilience.CallKind;
import com.ieltspath.commonresilience.DownstreamUnavailableException;
import com.ieltspath.commonresilience.ResilientCall;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Calls Access (credits) and Assessment (reviews) with the caller's gateway bearer token. Essay text is never logged. */
@Component
public class RestHumanReviewClient implements HumanReviewClient {
    private final RestClient access;
    private final RestClient assessment;
    private final ResilientCall resilientCall;

    @Autowired
    public RestHumanReviewClient(RestClient.Builder builder,
                                 @Value("${learning.access.base-url:http://localhost:8084}") String accessBaseUrl,
                                 @Value("${learning.assessment.base-url:http://localhost:8083}") String assessmentBaseUrl,
                                 ResilientCall resilientCall) {
        this.access = client(builder, accessBaseUrl);
        this.assessment = client(builder, assessmentBaseUrl);
        this.resilientCall = resilientCall;
    }

    RestHumanReviewClient(RestClient access, RestClient assessment) {
        this(access, assessment, defaultResilientCall());
    }

    RestHumanReviewClient(RestClient access, RestClient assessment, ResilientCall resilientCall) {
        this.access = access;
        this.assessment = assessment;
        this.resilientCall = resilientCall;
    }

    private static RestClient client(RestClient.Builder builder, String baseUrl) {
        var factory = DownstreamRequestFactory.create();
        return builder.clone().requestFactory(factory).baseUrl(baseUrl).build();
    }

    @Override
    public CreditCharge consumeCredit(UUID submissionId) {
        Credits credits = call(() -> access.post().uri("/internal/access/human-grading/consume")
                .headers(this::forward).body(Map.of("submissionId", submissionId)).retrieve().body(Credits.class),
                "access", CallKind.IDEMPOTENT_WRITE, false);
        return new CreditCharge(credits.remainingCredits(), Boolean.TRUE.equals(credits.charged()));
    }

    @Override
    public void refundCredit(UUID submissionId) {
        call(() -> access.post().uri("/internal/access/human-grading/refund")
                .headers(this::forward).body(Map.of("submissionId", submissionId)).retrieve().body(Credits.class),
                "access", CallKind.IDEMPOTENT_WRITE, false);
    }

    @Override
    public UUID createReview(CreateReview request) {
        Created created = call(() -> assessment.post().uri("/internal/assessments/human-reviews")
                .headers(this::forward).body(body(request)).retrieve().body(Created.class),
                "assessment", CallKind.WRITE, true);
        if (created.reviewSubmissionId() == null) throw unavailable();
        return created.reviewSubmissionId();
    }

    @Override
    public UUID createSpeakingReview(CreateSpeakingReview request) {
        Created created = call(() -> assessment.post().uri("/internal/assessments/human-reviews")
                .headers(this::forward).body(body(request)).retrieve().body(Created.class),
                "assessment", CallKind.WRITE, true);
        if (created.reviewSubmissionId() == null) throw unavailable();
        return created.reviewSubmissionId();
    }

    @Override
    public Review fetchReview(UUID reviewSubmissionId, UUID learnerId) {
        return call(() -> assessment.get().uri("/internal/assessments/human-reviews/{id}", reviewSubmissionId)
                .headers(this::forward).retrieve().body(Review.class), "assessment", CallKind.READ, false);
    }

    @Override
    public AudioUrl modelAnswerUrl(UUID reviewSubmissionId, int index) {
        return call(() -> {
            try {
                return assessment.get().uri("/internal/assessments/human-reviews/{id}/model-answers/{index}/url", reviewSubmissionId, index)
                        .headers(this::forward).retrieve().body(AudioUrl.class);
            } catch (HttpClientErrorException.NotFound none) {
                // Nothing recorded for this question, or the file is past its retention: the learner simply has nothing to play.
                throw new LearningRequestException(404, "MODEL_ANSWER_NOT_FOUND", "Giáo viên chưa thu giọng mẫu cho câu này, hoặc giọng mẫu đã hết thời gian lưu.");
            }
        }, "assessment", CallKind.READ, false);
    }

    @Override
    public Review cancelReview(UUID reviewSubmissionId) {
        return call(() -> assessment.post().uri("/internal/assessments/human-reviews/{id}/cancel", reviewSubmissionId)
                .headers(this::forward).retrieve().body(Review.class), "assessment", CallKind.WRITE, false);
    }

    /** The rubric criteria are left to Assessment: a Speaking review is always graded on FC, LR, GRA and PR. */
    private static Map<String, Object> body(CreateSpeakingReview request) {
        Map<String, Object> rubric = new java.util.LinkedHashMap<>();
        rubric.put("code", request.rubricCode());
        rubric.put("version", request.rubricVersion());
        rubric.put("criteria", java.util.List.of());
        Map<String, Object> body = new java.util.LinkedHashMap<>(Map.of("requestId", request.requestId(), "learnerId", request.learnerId(),
                "sourceSubmissionId", request.sourceSubmissionId(), "source", request.source(), "skill", "SPEAKING",
                "promptSnapshot", Map.of("stem", request.promptStem()), "rubric", rubric,
                "recordings", request.recordings().stream().map(recording -> Map.of(
                        "partNo", recording.partNo(), "questionNo", recording.questionNo(),
                        "question", recording.question(), "objectKey", recording.objectKey(),
                        "durationMs", recording.durationMs())).toList(),
                request.systemReason() == null ? "examinerId" : "systemReason",
                request.systemReason() == null ? request.examinerId() : request.systemReason()));
        return body;
    }

    /**
     * A review graded on a rubric sends the rubric's code and version. A short writing review ({@code task} SHORT) has no
     * rubric: it sends the checklist of the prompt inside the prompt snapshot, and the examiner judges each item.
     */
    private static Map<String, Object> body(CreateReview request) {
        Map<String, Object> prompt = new java.util.LinkedHashMap<>();
        prompt.put("stem", request.promptStem());
        // The chart of a Task 1 prompt, so the examiner sees what the learner saw.
        if (!request.images().isEmpty()) {
            prompt.put("images", request.images().stream()
                    .map(image -> image.altText() == null
                            ? Map.of("url", image.url())
                            : Map.of("url", image.url(), "altText", image.altText()))
                    .toList());
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("requestId", request.requestId());
        body.put("learnerId", request.learnerId());
        body.put("sourceSubmissionId", request.sourceSubmissionId());
        body.put("source", request.source());
        body.put("task", request.task());
        if ("SHORT".equals(request.task())) {
            prompt.put("checklist", request.checklist().stream()
                    .map(item -> Map.of("code", item.code(), "criterion", item.criterion())).toList());
        } else {
            Map<String, Object> rubric = new java.util.LinkedHashMap<>();
            rubric.put("code", request.rubricCode());
            rubric.put("version", request.rubricVersion());
            rubric.put("criteria", java.util.List.of());
            body.put("rubric", rubric);
            if (!request.taskPoints().isEmpty()) {
                prompt.put("taskPoints", request.taskPoints().stream()
                        .map(item -> Map.of("code", item.code(), "criterion", item.criterion())).toList());
            }
        }
        body.put("promptSnapshot", prompt);
        body.put("essay", request.essay());
        if (request.systemReason() != null) body.put("systemReason", request.systemReason());
        else body.put("examinerId", request.examinerId());
        return body;
    }

    /** {@code refusalIsDefinite}: a 4xx answer to a create call means nothing was created, unlike a timeout or a 5xx. */
    private <T> T call(Supplier<T> request, String target, CallKind kind, boolean refusalIsDefinite) {
        try {
            T body = resilientCall.call(target, kind, request);
            if (body == null) throw unavailable();
            return body;
        } catch (DownstreamUnavailableException exception) {
            throw unavailable();
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 402) {
                throw new LearningRequestException(402, "HUMAN_GRADING_CREDIT_REQUIRED",
                        "Hôm nay bạn đã dùng hết lượt chấm bài bởi giáo viên. Lượt mới có lại vào ngày mai.");
            }
            if (status == 409) {
                if ("GRADING_CANCEL_NOT_ALLOWED".equals(errorCode(exception))) {
                    throw new LearningRequestException(409, "REVIEW_CANCEL_NOT_ALLOWED",
                            "Chỉ có thể hủy yêu cầu khi đã quá hạn chấm và không còn lượt đổi giáo viên.");
                }
                if (refusalIsDefinite && "EXAMINER_UNAVAILABLE".equals(errorCode(exception))) {
                    throw new LearningRequestException(409, "EXAMINER_UNAVAILABLE",
                            "Giáo viên đã chọn hiện không thể nhận bài viết này; vui lòng chọn giáo viên khác.");
                }
                throw new LearningRequestException(409, "HUMAN_GRADING_CONFLICT", "Yêu cầu chấm bài bị xung đột.");
            }
            if (refusalIsDefinite && status >= 400 && status < 500 && status != 401) {
                throw new LearningRequestException(502, "HUMAN_REVIEW_REJECTED", "Yêu cầu chấm bài bởi giáo viên đã bị từ chối.");
            }
            throw unavailable();
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    private static String errorCode(RestClientResponseException exception) {
        try {
            ErrorBody body = exception.getResponseBodyAs(ErrorBody.class);
            return body == null ? null : body.code();
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    private void forward(HttpHeaders headers) {
        headers.setBearerAuth(GatewayRequestHeaders.bearerToken().orElseThrow(
                () -> new LearningRequestException(401, "UNAUTHORIZED", "Yêu cầu cần có phiên đăng nhập hợp lệ.")));
        headers.set(SecurityHeaders.CORRELATION_ID, GatewayRequestHeaders.correlationId());
    }

    private static LearningRequestException unavailable() {
        return new LearningRequestException(503, "HUMAN_REVIEW_UNAVAILABLE", "Dịch vụ chấm bài bởi giáo viên tạm thời không khả dụng.");
    }

    private static ResilientCall defaultResilientCall() {
        return ResilientCall.isolatedDefault();
    }

    private record Credits(int remainingCredits, Boolean charged) {}
    private record Created(UUID reviewSubmissionId) {}
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    private record ErrorBody(String code) {}
}
