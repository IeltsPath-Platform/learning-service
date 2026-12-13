package com.ieltspath.learning.application.writing.usecase;

import java.util.stream.Collectors;
import java.util.Set;
import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.application.shared.port.TopicCatalog;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.writing.service.EssayKnowledgeJudge;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.application.writing.port.HumanReviewClient.CreateReview;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * A learner with a human-grading credit asks a Mentor to review a lesson or Practice essay, graded by the AI or sent straight
 * to the examiner. Asking writes nothing to mastery; the finished grade does, when Assessment reports it (see
 * {@link ApplyHumanReviewResultUseCase}), and it changes no gate. The credit is spent once per essay (Access is
 * idempotent by essay id). It is given back only when this call spent it and Assessment refused the review outright; a
 * timeout or server error may have left the review behind, so the request is repeated (Assessment creates a review once
 * per request id) and, if it still fails, the credit stays with the essay and asking again reuses it. No call holds a
 * database transaction, and repeating the request returns the review already asked for.
 */
@Service
public class HumanReviewUseCase {
    private final ExaminerFallbackRepository fallbackSends;
    private CloseExaminerFallbackUseCase fallbackClosure;

    @org.springframework.beans.factory.annotation.Autowired
    void setFallbackClosure(CloseExaminerFallbackUseCase fallbackClosure) { this.fallbackClosure = fallbackClosure; }
    private final WritingSubmissionRepository essays;
    private final HumanReviewRequestRepository requests;
    private final HumanReviewClient client;
    private final GradingContent content;
    private final HumanReviewOutcomeRepository outcomes;
    private final ObjectMapper json;
    private final RevokeExaminerReviewUseCase revocation;
    private final PracticeAttemptRepository attempts;
    private final TopicCatalog topicCatalog;

    public HumanReviewUseCase(WritingSubmissionRepository essays, HumanReviewRequestRepository requests,
                              HumanReviewClient client, GradingContent content,
                              HumanReviewOutcomeRepository outcomes, ObjectMapper json,
                              RevokeExaminerReviewUseCase revocation, PracticeAttemptRepository attempts,
                              TopicCatalog topicCatalog, ExaminerFallbackRepository fallbackSends) {
        this.fallbackSends = fallbackSends;
        this.topicCatalog = topicCatalog;
        this.attempts = attempts;
        this.revocation = revocation;
        this.essays = essays;
        this.requests = requests;
        this.client = client;
        this.content = content;
        this.outcomes = outcomes;
        this.json = json;
    }

    /**
     * What the examiner's review taught the learner: the marked errors and weak criteria, as applied to mastery. Empty until the
     * review has been applied.
     */
    public List<JsonNode> studyPoints(UUID userId, UUID submissionId) {
        owned(userId, submissionId);
        return outcomes.studyPointsOf(submissionId)
                .map(stored -> {
                    try {
                        List<JsonNode> points = new ArrayList<>();
                        json.readTree(stored).forEach(points::add);
                        return points;
                    } catch (JsonProcessingException corrupt) {
                        throw new IllegalStateException("Stored human review study points are invalid", corrupt);
                    }
                })
                .orElse(List.of());
    }

    /**
     * The wording of each checklist item of a short writing answer, by item code, read from the prompt kept with the essay:
     * what the examiner's PASS or FAIL was about. Empty for an essay with no checklist. Reads only Learning's own data.
     */
    public Map<String, String> checklistCriteria(UUID userId, UUID submissionId) {
        Map<String, String> wording = new LinkedHashMap<>();
        for (EssayPrompt.ChecklistItem item : owned(userId, submissionId).prompt().checklist()) {
            if (item.code() != null && item.criterion() != null) wording.putIfAbsent(item.code(), item.criterion());
        }
        return wording;
    }

    /** The codes of the checklist items that do not decide whether the answer passes. */
    public Set<String> optionalChecklistCodes(UUID userId, UUID submissionId) {
        return owned(userId, submissionId).prompt().checklist().stream().filter(item -> !item.required())
                .map(EssayPrompt.ChecklistItem::code).collect(Collectors.toSet());
    }

    /**
     * Asks the chosen examiner for the review; returns the id of the review in Assessment. The learner picks the
     * examiner: nobody else receives the essay.
     */
    public UUID request(UUID userId, UUID submissionId, UUID examinerId) {
        if (examinerId == null) {
            throw new LearningRequestException(400, "EXAMINER_REQUIRED", "Vui lòng chọn giáo viên chấm bài.");
        }
        WritingSubmission essay = owned(userId, submissionId);
        // The essay of a Writing review is practice inside the review: the AI alone grades it, so no credit is spent.
        if (essay.practiceAttemptId() != null && attempts.findOwned(userId, essay.practiceAttemptId())
                .map(attempt -> attempt.origin() == PracticeOrigin.FREE).orElse(false)) {
            throw new LearningRequestException(409, "REVIEW_ESSAY_AI_ONLY",
                    "Bài viết của bài ôn tập chỉ do AI chấm, không gửi giáo viên được.");
        }
        var existing = requests.findReviewId(submissionId);
        if (existing.isPresent()) {
            requireNotCancelled(userId, existing.get());
            return existing.get();
        }
        if (essay.status() != WritingSubmissionStatus.GRADED && essay.status() != WritingSubmissionStatus.AWAITING_EXAMINER) {
            throw new LearningRequestException(409, "NOT_REVIEWABLE",
                    "Chỉ bài viết đã chấm hoặc đang chờ giáo viên mới có thể gửi chấm bởi giáo viên.");
        }
        // Sent in place of a failed AI grade: that request may already exist in Assessment, so no second one is made.
        if (fallbackSends.find(submissionId).filter(ExaminerFallbackRepository.Send::open).isPresent()) {
            throw new LearningRequestException(409, "EXAMINER_REVIEW_PENDING",
                    "Bài viết này đã được gửi đến giáo viên thay cho chấm AI và đang chờ chấm.", submissionId);
        }
        CreateReview request = prepare(essay, examinerId, false);

        boolean charged = client.consumeCredit(submissionId).charged();
        UUID reviewId;
        try {
            reviewId = createReview(request);
        } catch (LearningRequestException failure) {
            if (charged && refused(failure)) refund(submissionId);
            throw failure;
        }
        if (!requests.insert(submissionId, userId, reviewId)) {
            // A concurrent request stored first; both made the same review, so return the stored one.
            return requests.findReviewId(submissionId).orElse(reviewId);
        }
        return reviewId;
    }

    public CreateReview prepare(WritingSubmission essay, UUID examinerId, boolean fallback) {
        return prepare(essay, examinerId, fallback, 1);
    }

    public CreateReview prepare(WritingSubmission essay, UUID examinerId, boolean fallback, int generation) {
        EssayPrompt prompt = essay.prompt();
        // A short answer is judged against its checklist: it has no rubric, so Content is not asked for one.
        String rubricCode = null;
        Integer rubricVersion = null;
        List<HumanReviewClient.ChecklistItem> checklist = List.of();
        List<HumanReviewClient.ChecklistItem> taskPoints = List.of();
        if (prompt.shortPrompt()) {
            if (prompt.checklist().isEmpty()) {
                throw new LearningRequestException(409, "NOT_REVIEWABLE",
                        "Bài viết ngắn này không có danh sách kiểm tra để giáo viên chấm.");
            }
            checklist = prompt.checklist().stream()
                    .map(item -> new HumanReviewClient.ChecklistItem(item.code(), item.criterion())).toList();
        } else {
            LearningContentClient.Rubric rubric;
            try { rubric = content.getActiveRubric(prompt.task()); }
            catch (LearningRequestException failure) {
                if (!fallback || !"RUBRIC_UNAVAILABLE".equals(failure.getCode())) throw failure;
                rubric = new LearningContentClient.Rubric("IELTS_" + prompt.task(), prompt.task(), 1, null, List.of(), List.of());
            }
            rubricCode = rubric.code();
            rubricVersion = rubric.version();
            taskPoints = essay.isFree() ? List.of() : EssayKnowledgeJudge.taskPoints(prompt, this::knowledgePointCatalog).stream()
                    .map(point -> new HumanReviewClient.ChecklistItem(point.id().toString(), point.name()
                            + (point.description() == null || point.description().isBlank() ? "" : ": " + point.description())))
                    .toList();
        }

        UUID reviewRequestId = requestId(essay.id(), generation);
        if (!fallback && examinerId != null && fallbackSends.find(essay.id())
                .filter(send -> send.closedAt() != null).isPresent()) {
            reviewRequestId = UUID.nameUUIDFromBytes(("human-review-chosen:" + essay.id()).getBytes(StandardCharsets.UTF_8));
        }
        return new CreateReview(reviewRequestId, essay.userId(), essay.id(),
                essay.blockId() != null ? "LESSON" : "PRACTICE", prompt.task(), prompt.stem(),
                prompt.images().stream().map(image -> new HumanReviewClient.PromptImage(image.mediaUrl(), image.altText())).toList(),
                essay.essayText(), rubricCode, rubricVersion, examinerId, checklist, taskPoints,
                fallback ? "LLM_FAILED" : null);
    }

    private Map<UUID, LearningContentClient.KnowledgePoint> knowledgePointCatalog() {
        try {
            Map<UUID, LearningContentClient.KnowledgePoint> found = new LinkedHashMap<>();
            for (var topic : topicCatalog.topics(false)) {
                if (topic.knowledgePoints() == null) continue;
                for (var point : topic.knowledgePoints()) {
                    if (point != null && point.id() != null) found.putIfAbsent(point.id(), point);
                }
            }
            return found;
        } catch (LearningRequestException unavailable) {
            return Map.of();
        }
    }

    /** The Mentor's review of the essay, or PENDING while no Examiner has finished it. */
    public HumanReviewClient.Review review(UUID userId, UUID submissionId) {
        owned(userId, submissionId);
        UUID reviewId = requests.findReviewId(submissionId).orElseThrow(() -> new LearningRequestException(404,
                "NO_HUMAN_REVIEW", "Bài viết này chưa có yêu cầu chấm bởi giáo viên."));
        return client.fetchReview(reviewId, userId);
    }

    /**
     * The learner gives up a late review whose examiner can no longer be changed: Assessment closes the job, then the credit
     * goes back to the learner. Both steps are idempotent, so after a failure the learner asks again and the step that
     * already happened is not repeated. The essay then no longer finishes its lesson block, which is taken back when no
     * other essay keeps it done ({@link RevokeExaminerReviewUseCase}), after the credit has gone back and with no call open.
     */
    public HumanReviewClient.Review cancel(UUID userId, UUID reviewSubmissionId) {
        var fallback = fallbackClosure == null ? java.util.Optional.<com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.Send>empty()
                : fallbackClosure.findReview(userId, reviewSubmissionId, "WRITING");
        if (fallback.isPresent()) {
            var cancelled = fallback.get().open() ? client.cancelReview(reviewSubmissionId)
                    : new HumanReviewClient.Review(reviewSubmissionId, "CANCELLED", null, null, null, null, null, null, null, null, true);
            fallbackClosure.cancel(userId, fallback.get(), reviewSubmissionId);
            return cancelled;
        }
        UUID submissionId = requests.findSubmissionId(reviewSubmissionId, userId).orElseThrow(() -> new LearningRequestException(404,
                "NO_HUMAN_REVIEW", "Bài viết này chưa có yêu cầu chấm bởi giáo viên."));
        HumanReviewClient.Review cancelled = client.cancelReview(reviewSubmissionId);
        client.refundCredit(submissionId);
        revocation.execute(userId, submissionId);
        return cancelled;
    }

    /** A cancelled request is not asked again: the credit went back, and the learner sends the essay as a new one. */
    private void requireNotCancelled(UUID userId, UUID reviewId) {
        HumanReviewClient.Review review;
        try {
            review = client.fetchReview(reviewId, userId);
        } catch (LearningRequestException unavailable) {
            return; // A repeated request must not fail only because Assessment cannot be reached right now.
        }
        if (review != null && "CANCELLED".equals(review.status())) {
            throw new LearningRequestException(409, "REVIEW_CANCELLED",
                    "Yêu cầu chấm này đã bị hủy và lượt chấm đã được hoàn lại; vui lòng gửi bài viết lại như một bài mới.");
        }
    }

    private UUID createReview(CreateReview request) {
        return createWithRetry(() -> client.createReview(request));
    }

    /** Asks once more after a failure that may have left the review behind; the request id makes the repeat safe. */
    public static UUID createWithRetry(Supplier<UUID> create) {
        try {
            return create.get();
        } catch (LearningRequestException failure) {
            if (refused(failure) || failure.getStatus() == 401) throw failure;
            return create.get();
        }
    }

    /** Assessment answered that it did not create the review. */
    public static boolean refused(LearningRequestException failure) {
        return "HUMAN_GRADING_CONFLICT".equals(failure.getCode()) || "HUMAN_REVIEW_REJECTED".equals(failure.getCode())
                || "EXAMINER_UNAVAILABLE".equals(failure.getCode());
    }

    private WritingSubmission owned(UUID userId, UUID submissionId) {
        return essays.findOwned(submissionId, userId).orElseThrow(
                () -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài nộp."));
    }

    private void refund(UUID submissionId) {
        try {
            client.refundCredit(submissionId);
        } catch (RuntimeException ignored) {
            // The credit stays with the essay: asking again reuses it, so nothing is spent twice.
        }
    }

    /** The same essay always makes the same request, so Assessment creates its review once. */
    public static UUID requestId(UUID submissionId) {
        return requestId(submissionId, 1);
    }

    public static UUID requestId(UUID submissionId, int generation) {
        return com.ieltspath.learning.application.shared.service.ExaminerFallbackIdentity.requestId(submissionId, generation);
    }
}
