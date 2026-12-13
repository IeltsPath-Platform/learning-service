package com.ieltspath.learning.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.commonsecurity.config.CommonSecurityAutoConfiguration;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.curriculum.controller.LessonLearningController;
import com.ieltspath.learning.api.practice.controller.PracticeController;
import com.ieltspath.learning.api.review.controller.ReviewController;
import com.ieltspath.learning.api.review.dto.response.ReviewResponse;
import com.ieltspath.learning.api.review.dto.response.ReviewSubmissionResponse;
import com.ieltspath.learning.application.assessment.usecase.AssignTopicTestUseCase;
import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.curriculum.usecase.CompleteLessonUseCase;
import com.ieltspath.learning.application.curriculum.usecase.GetLessonUseCase;
import com.ieltspath.learning.application.curriculum.usecase.GetTopicLessonsUseCase;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.curriculum.usecase.SubmitLessonExerciseUseCase;
import com.ieltspath.learning.application.mastery.usecase.GetMasteryUseCase;
import com.ieltspath.learning.application.practice.usecase.GetLessonPracticeSetsUseCase;
import com.ieltspath.learning.application.practice.usecase.GetPracticeAttemptUseCase;
import com.ieltspath.learning.application.practice.usecase.ReviewPracticeAttemptUseCase;
import com.ieltspath.learning.application.practice.usecase.StartPracticeAttemptUseCase;
import com.ieltspath.learning.application.practice.usecase.SubmitPracticeAttemptUseCase;
import com.ieltspath.learning.application.review.usecase.GetReviewUseCase;
import com.ieltspath.learning.application.review.usecase.ListReviewsUseCase;
import com.ieltspath.learning.application.review.usecase.SubmitReviewUseCase;
import com.ieltspath.learning.application.review.usecase.SubmitTheoryCheckUseCase;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.writing.usecase.SubmitPracticeEssayUseCase;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.practice.vo.PracticeSubmission;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.review.vo.ReviewListEntry;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.ieltspath.learning.application.curriculum.result.LessonResult;
import com.ieltspath.learning.application.curriculum.result.SubmissionResult;
import com.ieltspath.learning.application.curriculum.result.TopicLessonsResult;
import com.ieltspath.learning.application.curriculum.result.TopicResult;
import com.ieltspath.learning.application.mastery.result.MasteryResult;
import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.review.result.ReviewResult;
import com.ieltspath.learning.application.review.result.ReviewSubmissionResult;
import com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;

@WebMvcTest(controllers = {LessonLearningController.class, ReviewController.class, PracticeController.class}, properties = {
        "spring.config.import=",
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "app.auth.internal-jwt-issuer=urn:code-base:api-gateway",
        "spring.jackson.default-property-inclusion=non_null"
})
@ImportAutoConfiguration(CommonSecurityAutoConfiguration.class)
class LessonLearningWebMvcTest {
    private static final byte[] INTERNAL_KEY = new byte[32];
    static {
        new SecureRandom().nextBytes(INTERNAL_KEY);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(INTERNAL_KEY));
    }

    private static final UUID USER = UUID.randomUUID();
    private static final UUID TOPIC = UUID.randomUUID();
    private static final UUID LESSON = UUID.randomUUID();
    private static final UUID BLOCK = UUID.randomUUID();
    private static final UUID QUESTION = UUID.randomUUID();
    private static final UUID FILL_QUESTION = UUID.randomUUID();
    private static final UUID REQUEST = UUID.randomUUID();
    private static final UUID REVIEW = UUID.randomUUID();
    private static final UUID KP = UUID.randomUUID();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean CurrentUserProvider currentUser;
    @MockitoBean GetTopicLessonsUseCase getTopicLessonsUseCase;
    @MockitoBean GetLessonUseCase getLessonUseCase;
    @MockitoBean SubmitLessonExerciseUseCase submitLessonExerciseUseCase;
    @MockitoBean CompleteLessonUseCase completeLessonUseCase;
    @MockitoBean RefreshLearningTopicsUseCase topics;
    @MockitoBean GetMasteryUseCase mastery;
    @MockitoBean ListReviewsUseCase listReviews;
    @MockitoBean SubmitTheoryCheckUseCase submitTheoryCheck;
    @MockitoBean GetReviewUseCase getReviewUseCase;
    @MockitoBean SubmitReviewUseCase submitReviewUseCase;
    @MockitoBean AssignTopicTestUseCase assignTopicTestUseCase;
    @MockitoBean GetLessonPracticeSetsUseCase practiceCatalog;
    @MockitoBean StartPracticeAttemptUseCase startPractice;
    @MockitoBean GetPracticeAttemptUseCase getPractice;
    @MockitoBean ReviewPracticeAttemptUseCase reviewPractice;
    @MockitoBean SubmitPracticeAttemptUseCase submitPractice;
    @MockitoBean SubmitPracticeEssayUseCase submitPracticeEssay;
    @MockitoBean com.ieltspath.learning.application.writing.usecase.SubmitPracticeEssayToExaminerUseCase submitPracticeEssayToExaminer;
    @MockitoBean com.ieltspath.learning.application.speaking.usecase.CreateLessonSpeakingSubmissionUseCase createLessonSpeaking;

    @BeforeEach
    void verifiedIdentity() {
        when(currentUser.requireUserId()).thenReturn(USER);
    }

    @Test
    void practiceStartAndReadHideAnswersBeforeSubmission() throws Exception {
        UUID attemptId = UUID.randomUUID();
        UUID packageId = UUID.randomUUID();
        var view = new PracticeAttemptView(attemptId, packageId, UUID.randomUUID(), "Passage", null,
                List.of(new LessonResult.Question(QUESTION, 1, "Question", null, "Hint")));
        when(startPractice.execute(USER, LESSON, packageId)).thenReturn(view);
        when(getPractice.execute(USER, attemptId)).thenReturn(new GetPracticeAttemptUseCase.Result(view, null));
        var started = body(mvc.perform(authenticated(post("/api/learning/lessons/{id}/practice-attempts", LESSON)
                .contentType(MediaType.APPLICATION_JSON).content("{\"packageId\":\"" + packageId + "\"}")))
                .andExpect(status().isCreated()).andReturn());
        var fetched = body(mvc.perform(authenticated(get("/api/learning/practice-attempts/{id}", attemptId)))
                .andExpect(status().isOk()).andReturn());
        assertEquals("Hint", started.path("questions").get(0).path("hint").asText());
        assertFalse(started.toString().contains("answerSpec"));
        assertFalse(started.toString().contains("explanation"));
        assertFalse(fetched.toString().contains("answerSpec"));
        assertFalse(fetched.toString().contains("explanation"));
    }

    @Test
    void aPracticeEssaySentToAnExaminerComesBackAwaitingTheExaminer() throws Exception {
        UUID attemptId = UUID.randomUUID();
        UUID essay = UUID.randomUUID();
        UUID examiner = UUID.randomUUID();
        when(submitPracticeEssayToExaminer.execute(USER, attemptId, QUESTION, REQUEST, "My essay", examiner))
                .thenReturn(new com.ieltspath.learning.application.writing.result.WritingSubmissionResult(essay, "AWAITING_EXAMINER",
                        "TASK_1", 2, null, null, null, null, null, null, null, "My essay"));
        String request = json.writeValueAsString(Map.of("requestId", REQUEST, "essayText", "My essay", "examinerId", examiner));

        mvc.perform(authenticated(post("/api/learning/practice-attempts/{id}/essays/{q}/examiner-submissions", attemptId, QUESTION)
                        .contentType(MediaType.APPLICATION_JSON).content(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.submissionId").value(essay.toString()))
                .andExpect(jsonPath("$.status").value("AWAITING_EXAMINER"));
    }

    @Test
    void theRecordedAnswerOfAPracticeAttemptIsOpenedForTheAttemptAndComesBackCreated() throws Exception {
        UUID attemptId = UUID.randomUUID();
        UUID submission = UUID.randomUUID();
        // No gradingMode in the request: the controller passes null and the use case reads that as the AI.
        when(createLessonSpeaking.execute(eq(USER), eq(attemptId), eq(REQUEST), eq(true), isNull()))
                .thenReturn(new com.ieltspath.learning.application.speaking.result.SpeakingSubmissionResult(submission,
                        UUID.randomUUID(), com.ieltspath.learning.domain.speaking.vo.SpeakingScope.FULL,
                        com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus.UPLOADING, 5, null,
                        java.time.Instant.now(), java.util.List.of()));
        String request = json.writeValueAsString(Map.of("requestId", REQUEST, "consent", true));

        mvc.perform(authenticated(post("/api/learning/practice-attempts/{id}/speaking-submissions", attemptId)
                        .contentType(MediaType.APPLICATION_JSON).content(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(submission.toString()))
                .andExpect(jsonPath("$.status").value("UPLOADING"));
    }

    @Test
    void theRecordedAnswerNeedsARequestId() throws Exception {
        mvc.perform(authenticated(post("/api/learning/practice-attempts/{id}/speaking-submissions", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"consent\":true}")))
                .andExpect(status().isUnprocessableEntity());
        org.mockito.Mockito.verifyNoInteractions(createLessonSpeaking);
    }

    @Test
    void aPracticeEssayCannotBeSentWithoutChoosingTheExaminer() throws Exception {
        String request = json.writeValueAsString(Map.of("requestId", REQUEST, "essayText", "My essay"));

        mvc.perform(authenticated(post("/api/learning/practice-attempts/{id}/essays/{q}/examiner-submissions",
                        UUID.randomUUID(), QUESTION).contentType(MediaType.APPLICATION_JSON).content(request)))
                // The service answers a request that fails validation with 422, as for every other body.
                .andExpect(status().isUnprocessableEntity());
        org.mockito.Mockito.verifyNoInteractions(submitPracticeEssayToExaminer);
    }

    @Test
    void practiceSubmissionResponseSaysWhetherACreatedReviewBlocks() throws Exception {
        UUID attemptId = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        UUID kpId = UUID.randomUUID();
        when(submitPractice.execute(eq(USER), eq(attemptId), any())).thenReturn(new PracticeSubmission(attemptId,
                1, 2, 0.5, false, true, List.of(), null,
                List.of(new PracticeSubmission.ReviewCreated(reviewId, kpId, "PRACTICE", false))));
        String request = json.writeValueAsString(Map.of("requestId", REQUEST,
                "answers", List.of(Map.of("questionVersionId", QUESTION, "answer", "A"))));

        mvc.perform(authenticated(post("/api/learning/practice-attempts/{id}/submissions", attemptId)
                        .contentType(MediaType.APPLICATION_JSON).content(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewsCreated[0].blocking").value(false))
                .andExpect(jsonPath("$.reviewsCreated[0].stage").value("PRACTICE"));
    }

    @Test
    void aSubmittedPracticeAttemptCanBeReviewedWithItsResult() throws Exception {
        UUID attemptId = UUID.randomUUID();
        var view = new PracticeAttemptView(attemptId, UUID.randomUUID(), UUID.randomUUID(), null, null,
                List.of(new LessonResult.Question(QUESTION, 1, "Question", null, null)));
        var saved = new com.ieltspath.learning.domain.practice.vo.PracticeSubmission(attemptId, 1, 1, 1.0, true, true,
                List.of(new com.ieltspath.learning.domain.practice.vo.PracticeSubmission.Answer(QUESTION, true, "B", "Because.")),
                null, List.of());
        when(reviewPractice.execute(USER, attemptId)).thenReturn(new ReviewPracticeAttemptUseCase.Result(view, saved));

        var review = body(mvc.perform(authenticated(get("/api/learning/practice-attempts/{id}/review", attemptId)))
                .andExpect(status().isOk()).andReturn());

        assertEquals("Question", review.path("attempt").path("questions").get(0).path("stem").asText());
        assertTrue(review.path("result").path("passed").asBoolean());
        assertEquals("B", review.path("result").path("results").get(0).path("correctAnswer").asText());
        assertFalse(review.toString().contains("answerSpec"));
    }

    @Test
    void anOpenPracticeAttemptCannotBeReviewed() throws Exception {
        UUID attemptId = UUID.randomUUID();
        when(reviewPractice.execute(USER, attemptId)).thenThrow(
                new LearningRequestException(409, "ATTEMPT_NOT_SUBMITTED", "Practice attempt is still open"));

        mvc.perform(authenticated(get("/api/learning/practice-attempts/{id}/review", attemptId)))
                .andExpect(status().isConflict());
    }

    @Test
    void anExerciseSubmissionCarriesTheXpAndHeartsOfTheSubmission() throws Exception {
        var summary = new com.ieltspath.learning.domain.gamification.vo.GamificationSummary(40, false, 1240, 2, false, 1, 4,
                Instant.parse("2026-10-18T05:00:00Z"));
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenReturn(new SubmissionResult(
                true, true, List.of(new SubmissionResult.AnswerResult(QUESTION, true, "A", "Why")), summary));

        JsonNode block = body(mvc.perform(authenticated(submission(validBody())))
                .andExpect(status().isOk()).andReturn()).path("gamification");

        assertEquals(40, block.path("xpEarned").asInt());
        assertFalse(block.path("xpCapped").asBoolean());
        assertEquals(1240, block.path("totalXp").asInt());
        assertEquals(2, block.path("level").asInt());
        assertEquals(1, block.path("heartsLost").asInt());
        assertEquals(4, block.path("heartsRemaining").asInt());
        assertEquals("2026-10-18T05:00:00Z", block.path("nextHeartAt").asText());
    }

    @Test
    void aSubmissionThatCostsNoHeartsOmitsTheHeartFields() throws Exception {
        var reviewSummary = new com.ieltspath.learning.domain.gamification.vo.GamificationSummary(10, true, 510, 1, false);
        var review = new ReviewSubmissionResult("DONE", true,
                List.of(new SubmissionResult.AnswerResult(QUESTION, true, "A", "Why")), null, "PRACTICE", 0,
                reviewSummary);

        JsonNode block = json.valueToTree(ReviewSubmissionResponse.from(review)).path("gamification");

        assertEquals(10, block.path("xpEarned").asInt());
        assertTrue(block.path("xpCapped").asBoolean(), "XP past the daily cap is reported");
        assertTrue(block.path("heartsRemaining").isNull() || !block.has("heartsRemaining"));
    }

    @Test
    void aPracticeSubmissionResponseKeepsTheGamificationBlock() throws Exception {
        var summary = new com.ieltspath.learning.domain.gamification.vo.GamificationSummary(60, false, 300, 1, false, 2, 3,
                Instant.parse("2026-10-18T05:00:00Z"));
        var submission = new com.ieltspath.learning.domain.practice.vo.PracticeSubmission(UUID.randomUUID(), 3, 5, 60.0, false,
                true, List.of(), null, List.of(), List.of(), summary);

        JsonNode block = json.valueToTree(
                com.ieltspath.learning.api.practice.dto.response.PracticeSubmissionResponse.from(submission)).path("gamification");

        assertEquals(60, block.path("xpEarned").asInt());
        assertEquals(3, block.path("heartsRemaining").asInt());
    }

    @Test
    void aLearnerWithNoHeartsIsRefusedWithTheTimeOfTheNextHeartAndTheRefillPrice() throws Exception {
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenThrow(
                new com.ieltspath.learning.domain.gamification.exception.HeartsDepletedException(
                        Instant.parse("2026-10-18T05:00:00Z"), 5));

        mvc.perform(authenticated(submission(validBody())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HEARTS_DEPLETED"))
                .andExpect(jsonPath("$.nextHeartAt").value("2026-10-18T05:00:00Z"))
                .andExpect(jsonPath("$.refillCost").value(5));
    }

    @Test
    void listsOwnedReviewsWithSkillAndRejectsExcessiveLimit() throws Exception {
        when(listReviews.execute(USER, ReviewStatus.PENDING, LearningSkill.READING, 20))
                .thenReturn(List.of(new ReviewListEntry(REVIEW, KP, LESSON, LearningSkill.READING,
                        ReviewStage.THEORY, Instant.parse("2026-10-01T00:00:00Z"))));
        mvc.perform(authenticated(get("/api/learning/reviews").param("skill", "READING")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].skill").value("READING"))
                .andExpect(jsonPath("$[0].stage").value("THEORY"));
        mvc.perform(authenticated(get("/api/learning/reviews").param("limit", "101")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void vocabularySenseIdsAreReturnedByTheLearnerLessonEndpoint() throws Exception {
        List<UUID> senseIds = List.of(UUID.randomUUID(), UUID.randomUUID());
        var vocabulary = new LessonResult.Block(UUID.randomUUID(), "VOCABULARY", null, 0, null, null,
                senseIds, null, null, null, null);
        when(getLessonUseCase.execute(USER, LESSON)).thenReturn(new LessonResult(LESSON, TOPIC, "L1", "Lesson", null,
                1, "AVAILABLE", List.of(vocabulary)));

        JsonNode response = body(mvc.perform(authenticated(get("/api/learning/lessons/{id}", LESSON)))
                .andExpect(status().isOk()).andReturn());
        JsonNode block = response.path("blocks").get(0);

        assertEquals("VOCABULARY", block.path("blockType").asText());
        assertEquals(json.valueToTree(senseIds.stream().map(UUID::toString).toList()),
                block.path("vocabularySenseIds"));
        assertEquals(Set.of("blockId", "blockType", "sortOrder", "vocabularySenseIds"), keys(block));
    }

    @Test
    void unpassedQuestionsHaveExactAllowlistAndPreserveNullFillOptions() throws Exception {
        when(getLessonUseCase.execute(USER, LESSON)).thenReturn(lesson(false));
        JsonNode response = body(mvc.perform(authenticated(get("/api/learning/lessons/{id}", LESSON)))
                .andExpect(status().isOk()).andReturn());

        JsonNode passage = response.path("blocks").get(0).path("asset");
        assertEquals("Passage text", passage.path("textContent").asText());
        JsonNode block = response.path("blocks").get(1);
        assertEquals(Set.of("blockId", "blockType", "blockKind", "sortOrder", "passed", "questions"), keys(block));
        assertFalse(block.path("passed").asBoolean());
        assertFalse(block.has("solutions"));
        assertQuestionAllowlist(block.path("questions").get(0));
        assertEquals(Set.of("optionKey", "content", "sortOrder"), keys(
                block.path("questions").get(0).path("options").get(0)));
        JsonNode fill = block.path("questions").get(1);
        assertQuestionAllowlist(fill);
        assertTrue(fill.has("options"));
        assertTrue(fill.path("options").isNull());
        assertFalse(response.toString().contains("answerSpec"));
        assertFalse(response.toString().contains("explanation"));
        assertFalse(response.toString().contains("knowledgePointIds"));
        assertFalse(response.toString().contains("correctAnswer"));
    }

    @Test
    void passedBlockRevealsSolutionsSeparatelyFromAllowlistedQuestions() throws Exception {
        when(getLessonUseCase.execute(USER, LESSON)).thenReturn(lesson(true));
        JsonNode response = body(mvc.perform(authenticated(get("/api/learning/lessons/{id}", LESSON)))
                .andExpect(status().isOk()).andReturn());
        JsonNode block = response.path("blocks").get(1);
        assertTrue(block.path("passed").asBoolean());
        assertQuestionAllowlist(block.path("questions").get(0));
        assertQuestionAllowlist(block.path("questions").get(1));
        JsonNode solution = block.path("solutions").get(0);
        assertEquals(Set.of("questionVersionId", "correctAnswer", "explanation"), keys(solution));
        assertEquals("A", solution.path("correctAnswer").asText());
        assertEquals("The main idea", solution.path("explanation").asText());
        assertFalse(block.has("answerSpec"));
        assertFalse(block.has("knowledgePointIds"));
    }

    @Test
    void failedSubmissionReturnsTheAnswerAndExplanation() throws Exception {
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenReturn(new SubmissionResult(
                false, false, List.of(new SubmissionResult.AnswerResult(QUESTION, false,
                "A", "The main idea"))));
        JsonNode response = body(mvc.perform(authenticated(submission(validBody())))
                .andExpect(status().isOk()).andReturn());
        assertEquals(Set.of("blockPassed", "lessonCompleted", "results"), keys(response));
        assertEquals(Set.of("questionVersionId", "correct", "hint", "correctAnswer", "explanation"), keys(response.path("results").get(0)));
        assertTrue(response.path("results").get(0).path("hint").isNull());
        assertEquals("A", response.path("results").get(0).path("correctAnswer").asText());
        assertEquals("The main idea", response.path("results").get(0).path("explanation").asText());
        assertFalse(response.path("results").get(0).path("correct").asBoolean());
        verify(submitLessonExerciseUseCase).execute(USER, LESSON, BLOCK,
                new SubmitExerciseCommand(REQUEST, List.of(new SubmitExerciseCommand.Answer(QUESTION, "A"))));
    }

    @Test
    void openedHintsAreReturnedInFailedSubmissionAndLessonQuestions() throws Exception {
        String hint = "Compare the scope of the options.";
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenReturn(new SubmissionResult(
                false, false, List.of(new SubmissionResult.AnswerResult(QUESTION, false, "A", "Explanation", hint))));
        JsonNode answer = body(mvc.perform(authenticated(submission(validBody())))
                .andExpect(status().isOk()).andReturn()).path("results").get(0);
        assertEquals(Set.of("questionVersionId", "correct", "hint", "correctAnswer", "explanation"), keys(answer));
        assertEquals(hint, answer.path("hint").asText());

        var exercise = new LessonResult.Block(BLOCK, "EXERCISE", "EXERCISE", 1, null, null, null,
                false, List.of(new LessonResult.Question(QUESTION, 1, "Choose the main idea", null, hint)), null, null);
        when(getLessonUseCase.execute(USER, LESSON)).thenReturn(new LessonResult(LESSON, TOPIC, "L1", "Lesson", null, 1,
                "AVAILABLE", List.of(exercise)));
        JsonNode question = body(mvc.perform(authenticated(get("/api/learning/lessons/{id}", LESSON)))
                .andExpect(status().isOk()).andReturn()).path("blocks").get(0).path("questions").get(0);
        assertEquals(Set.of("questionVersionId", "sortOrder", "stem", "options", "hint"), keys(question));
        assertEquals(hint, question.path("hint").asText());
    }

    @Test
    void reviewSetsCarryHintsAndEveryAnsweredSetShowsItsSolutions() {
        var question = new LessonResult.Question(QUESTION, 1, "Choose one", null, "Look at the first sentence.");
        var review = new ReviewResult(REVIEW, "PENDING", LESSON, List.of(), new ReviewResult.ReviewSet(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "Passage", null, List.of(question)),
                KP, LearningSkill.READING, "PRACTICE", null, "KNOWLEDGE_POINT", 0, 2, List.of());
        JsonNode reviewQuestion = json.valueToTree(ReviewResponse.from(review)).path("set").path("questions").get(0);
        assertEquals(Set.of("questionVersionId", "sortOrder", "stem", "options", "hint"), keys(reviewQuestion));
        assertEquals("Look at the first sentence.", reviewQuestion.path("hint").asText());
        for (boolean passed : List.of(false, true)) {
            var result = new ReviewSubmissionResult(passed ? "DONE" : "PENDING", passed,
                    List.of(new SubmissionResult.AnswerResult(QUESTION, false, "A", "Explanation", "Hidden hint")),
                    null, passed ? "PRACTICE" : "THEORY", 1);
            JsonNode answer = json.valueToTree(ReviewSubmissionResponse.from(result)).path("results").get(0);
            assertTrue(answer.path("hint").isNull());
            assertFalse(answer.has("answerSpec"));
            assertEquals("A", answer.path("correctAnswer").asText());
            assertEquals("Explanation", answer.path("explanation").asText());
        }
    }

    @Test
    void passedSubmissionIncludesAnswerAndExplanation() throws Exception {
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenReturn(new SubmissionResult(
                true, true, List.of(new SubmissionResult.AnswerResult(QUESTION, true,
                "A", "The main idea"))));
        JsonNode response = body(mvc.perform(authenticated(submission(validBody())))
                .andExpect(status().isOk()).andReturn());
        JsonNode answer = response.path("results").get(0);
        assertEquals(Set.of("questionVersionId", "correct", "correctAnswer", "explanation", "hint"), keys(answer));
        assertTrue(answer.path("hint").isNull());
        assertEquals("A", answer.path("correctAnswer").asText());
    }

    enum LessonAction { READ, SUBMIT, COMPLETE }

    @ParameterizedTest
    @EnumSource(LessonAction.class)
    void reviewGateUsesExactErrorShapeForEveryLessonAction(LessonAction action) throws Exception {
        var gate = new LearningGateException("REVIEW_REQUIRED", List.of(new PendingReview(REVIEW, LESSON, KP)));
        when(getLessonUseCase.execute(USER, LESSON)).thenThrow(gate);
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenThrow(gate);
        when(completeLessonUseCase.execute(USER, LESSON)).thenThrow(gate);

        JsonNode response = body(mvc.perform(authenticated(lessonAction(action)))
                .andExpect(status().isForbidden()).andReturn());
        assertEquals(Set.of("message", "detail", "code", "reviews"), keys(response));
        assertEquals("REVIEW_REQUIRED", response.path("code").asText());
        assertFalse(response.path("detail").asText().isBlank());
        JsonNode review = response.path("reviews").get(0);
        assertEquals(Set.of("reviewId", "lessonId", "knowledgePointId"), keys(review));
        assertEquals(REVIEW.toString(), review.path("reviewId").asText());
        assertEquals(LESSON.toString(), review.path("lessonId").asText());
        assertEquals(KP.toString(), review.path("knowledgePointId").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TOPIC_LOCKED", "LESSON_LOCKED"})
    void otherGatesOmitReviews(String code) throws Exception {
        when(getLessonUseCase.execute(USER, LESSON)).thenThrow(new LearningGateException(code, List.of()));
        JsonNode response = body(mvc.perform(authenticated(get("/api/learning/lessons/{id}", LESSON)))
                .andExpect(status().isForbidden()).andReturn());
        assertEquals(Set.of("message", "detail", "code"), keys(response));
        assertEquals(code, response.path("code").asText());
    }

    @ParameterizedTest
    @EnumSource(LessonAction.class)
    void practiceGateNamesTheLessonsWhosePracticeIsOpen(LessonAction action) throws Exception {
        var earlier = UUID.randomUUID();
        var gate = new LearningGateException("PRACTICE_REQUIRED", List.of(), List.of(earlier));
        when(getLessonUseCase.execute(USER, LESSON)).thenThrow(gate);
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenThrow(gate);
        when(completeLessonUseCase.execute(USER, LESSON)).thenThrow(gate);

        JsonNode response = body(mvc.perform(authenticated(lessonAction(action)))
                .andExpect(status().isForbidden()).andReturn());
        assertEquals(Set.of("message", "detail", "code", "lessonIds"), keys(response));
        assertEquals("PRACTICE_REQUIRED", response.path("code").asText());
        assertEquals(earlier.toString(), response.path("lessonIds").get(0).asText());
        assertEquals(1, response.path("lessonIds").size());
    }

    static Stream<String> invalidBodies() {
        return Stream.of("{}", "{\"requestId\":\"" + REQUEST + "\"}",
                "{\"requestId\":\"" + REQUEST + "\",\"answers\":null}",
                "{\"requestId\":\"" + REQUEST + "\",\"answers\":[null]}",
                "{\"requestId\":\"" + REQUEST + "\",\"answers\":[{\"answer\":\"A\"}]}",
                "{\"requestId\":\"" + REQUEST + "\",\"answers\":[{\"questionVersionId\":\""
                        + QUESTION + "\",\"answer\":1}]}", "{malformed");
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    void malformedRequestsReturn422WithoutCallingUseCase(String request) throws Exception {
        JsonNode response = body(mvc.perform(authenticated(submission(request)))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals(Set.of("message", "detail"), keys(response));
        assertEquals("Dữ liệu gửi lên không hợp lệ.", response.path("detail").asText());
        verifyNoInteractions(getTopicLessonsUseCase, getLessonUseCase, submitLessonExerciseUseCase, completeLessonUseCase);
    }

    static Stream<List<Map<String, Object>>> invalidAnswerSets() {
        Map<String, Object> answer = Map.of("questionVersionId", QUESTION, "answer", "A");
        return Stream.of(List.of(), List.of(answer, answer),
                List.of(Map.of("questionVersionId", UUID.randomUUID(), "answer", "A")));
    }

    @ParameterizedTest
    @MethodSource("invalidAnswerSets")
    void missingDuplicateAndForeignAnswersMapUseCaseFailureTo422(List<Map<String, Object>> answers)
            throws Exception {
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenThrow(new LearningRequestException(
                422, "INVALID_ANSWERS", "Submit one answer for every exercise question"));
        String request = json.writeValueAsString(Map.of("requestId", REQUEST, "answers", answers));
        JsonNode response = body(mvc.perform(authenticated(submission(request)))
                .andExpect(status().isUnprocessableEntity()).andReturn());
        assertEquals(Set.of("message", "detail", "code"), keys(response));
        assertEquals("INVALID_ANSWERS", response.path("code").asText());
        verify(submitLessonExerciseUseCase).execute(eq(USER), eq(LESSON), eq(BLOCK), any());
    }

    @Test
    void requestConflictMapsTo409WithoutReviews() throws Exception {
        when(submitLessonExerciseUseCase.execute(eq(USER), eq(LESSON), eq(BLOCK), any())).thenThrow(new LearningRequestException(
                409, "REQUEST_CONFLICT", "requestId belongs to another submission"));
        JsonNode response = body(mvc.perform(authenticated(submission(validBody())))
                .andExpect(status().isConflict()).andReturn());
        assertEquals(Set.of("message", "detail", "code"), keys(response));
        assertEquals("REQUEST_CONFLICT", response.path("code").asText());
    }

    @Test
    void listMasteryAndCompletionRoutesUseVerifiedIdentity() throws Exception {
        when(topics.execute(USER)).thenReturn(List.of(
                new TopicResult(TOPIC, "FIRST", "First topic", 1, TopicStatus.IN_PROGRESS, 2, null),
                new TopicResult(UUID.randomUUID(), "PAID", "Paid topic", 2, TopicStatus.LOCKED, 0,
                        "PREMIUM_CONTENT")));
        when(getTopicLessonsUseCase.execute(USER, TOPIC)).thenReturn(new TopicLessonsResult(TOPIC,
                List.of(new TopicLessonsResult.LessonSummary(LESSON, "L1", "First lesson", 1, "COMPLETED")),
                "AVAILABLE"));
        when(mastery.execute(USER)).thenReturn(List.of(new MasteryResult(KP, TOPIC, 0.729, 4)));
        when(completeLessonUseCase.execute(USER, LESSON)).thenReturn(LESSON);

        mvc.perform(authenticated(get("/api/learning/topics")).header("X-User-Id", UUID.randomUUID()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$[0].completedLessonCount").value(2))
                .andExpect(jsonPath("$[0].accessLevel").value("FREE"))
                .andExpect(jsonPath("$[1].accessLevel").value("PREMIUM"));
        mvc.perform(authenticated(get("/api/learning/topics/{id}/lessons", TOPIC)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.testStatus").value("AVAILABLE"))
                .andExpect(jsonPath("$.lessons[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.lessons[0].paywall").value(false))
                .andExpect(jsonPath("$.lessons[0].freePreview").value(false));
        mvc.perform(authenticated(get("/api/learning/mastery")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].knowledgePointId").value(KP.toString()))
                .andExpect(jsonPath("$[0].mastery").value(0.729)).andExpect(jsonPath("$[0].evidenceCount").value(4));
        mvc.perform(authenticated(post("/api/learning/lessons/{id}/complete", LESSON)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lessonId").value(LESSON.toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        verify(topics).execute(USER);
        verify(getTopicLessonsUseCase).execute(USER, TOPIC);
        verify(mastery).execute(USER);
        verify(completeLessonUseCase).execute(USER, LESSON);
    }

    @Test
    void paywallGateMapsToForbiddenWithExplicitCode() throws Exception {
        when(completeLessonUseCase.execute(USER, LESSON)).thenThrow(
                new com.ieltspath.learning.domain.curriculum.exception.LearningGateException("PAYWALL", List.of()));

        JsonNode response = body(mvc.perform(authenticated(post("/api/learning/lessons/{id}/complete", LESSON)))
                .andExpect(status().isForbidden()).andReturn());

        assertEquals("PAYWALL", response.path("code").asText());
    }

    enum ProtectedRoute { TOPICS, TOPIC_LESSONS, LESSON, SUBMISSION, COMPLETE, MASTERY }

    @ParameterizedTest
    @EnumSource(ProtectedRoute.class)
    void everyLearnerRouteRequiresAuthentication(ProtectedRoute route) throws Exception {
        MockHttpServletRequestBuilder request = switch (route) {
            case TOPICS -> get("/api/learning/topics");
            case TOPIC_LESSONS -> get("/api/learning/topics/{id}/lessons", TOPIC);
            case LESSON -> get("/api/learning/lessons/{id}", LESSON);
            case SUBMISSION -> submission(validBody());
            case COMPLETE -> post("/api/learning/lessons/{id}/complete", LESSON);
            case MASTERY -> get("/api/learning/mastery");
        };
        mvc.perform(request).andExpect(status().isUnauthorized());
        verifyNoInteractions(topics, getTopicLessonsUseCase, getLessonUseCase, submitLessonExerciseUseCase,
                completeLessonUseCase, mastery, currentUser);
    }

    private LessonResult lesson(boolean passed) {
        var choice = new LessonResult.Question(QUESTION, 1, "Choose the main idea",
                List.of(new LessonResult.Option("A", "Main idea", 1)));
        var fill = new LessonResult.Question(FILL_QUESTION, 2, "Complete one word", null);
        var asset = new LessonResult.Asset(UUID.randomUUID(), "PASSAGE", "Passage text", null, null, null);
        var passage = new LessonResult.Block(UUID.randomUUID(), "ASSET", null, 1, null, asset, null,
                null, null, null, null);
        var exercise = new LessonResult.Block(BLOCK, "EXERCISE", "EXERCISE", 2, null, null, null,
                passed, List.of(choice, fill), passed ? List.of(
                new LessonResult.Solution(QUESTION, "A", "The main idea"),
                new LessonResult.Solution(FILL_QUESTION, "critics", "A word from the passage")) : null, null);
        return new LessonResult(LESSON, TOPIC, "L1", "First lesson", null, 1, "AVAILABLE",
                List.of(passage, exercise));
    }

    private MockHttpServletRequestBuilder lessonAction(LessonAction action) throws Exception {
        return switch (action) {
            case READ -> get("/api/learning/lessons/{id}", LESSON);
            case SUBMIT -> submission(validBody());
            case COMPLETE -> post("/api/learning/lessons/{id}/complete", LESSON);
        };
    }

    private MockHttpServletRequestBuilder authenticated(MockHttpServletRequestBuilder request) {
        return request.with(jwt().jwt(token -> token.subject(USER.toString()))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_CUSTOMER")));
    }

    private MockHttpServletRequestBuilder submission(String request) {
        return post("/api/learning/lessons/{id}/exercises/{blockId}/submissions", LESSON, BLOCK)
                .contentType(MediaType.APPLICATION_JSON).content(request);
    }

    private String validBody() throws Exception {
        return json.writeValueAsString(Map.of("requestId", REQUEST, "answers",
                List.of(Map.of("questionVersionId", QUESTION, "answer", "A"))));
    }

    private JsonNode body(MvcResult result) throws Exception {
        JsonNode response = json.readTree(result.getResponse().getContentAsString());
        if (result.getResponse().getStatus() >= 400 && response.has("detail")) {
            assertEquals(response.get("detail"), response.get("message"));
            assertTrue(com.ieltspath.commonsecurity.error.VietnameseErrorMessages.isVietnamese(response.path("message").asText()));
        }
        return response;
    }

    private Set<String> keys(JsonNode node) {
        Set<String> fields = new HashSet<>();
        node.fieldNames().forEachRemaining(fields::add);
        return fields;
    }

    private void assertQuestionAllowlist(JsonNode question) {
        assertEquals(Set.of("questionVersionId", "sortOrder", "stem", "options", "hint"), keys(question));
        assertTrue(question.path("hint").isNull());
    }
}
