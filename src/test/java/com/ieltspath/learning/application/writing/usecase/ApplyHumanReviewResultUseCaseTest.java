package com.ieltspath.learning.application.writing.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.review.service.ErrorTrapReviews;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.TopicCatalog;
import com.ieltspath.learning.application.writing.command.HumanReviewResult;
import com.ieltspath.learning.application.writing.service.InMemoryCountedPrompts;
import com.ieltspath.learning.application.writing.service.WritingCriterionReviews;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.transaction.PlatformTransactionManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ApplyHumanReviewResultUseCaseTest {
    private static final UUID LEARNER = id(1), ESSAY = id(2), REVIEW = id(3), LESSON = id(4), BLOCK = id(5);
    private static final UUID TR = id(10), CC = id(11), TRAP_LINKER = id(12), PARENT_LINKER = id(13), QV = id(14);
    private static final UUID QUESTION = id(15), OTHER_ESSAY = id(20), OTHER_REVIEW = id(21);
    private static final Instant NOW = Instant.parse("2026-11-05T00:00:00Z");

    private LearnerLock lock;
    private WritingSubmissionRepository essays;
    private HumanReviewRequestRepository requests;
    private PracticeAttemptRepository attempts;
    private LearningContentClient content;
    private ErrorTrapCatalog traps;
    private LessonAccess access;
    private KnowledgeEvidenceRepository evidence;
    private MasteryProfileUpdater profiles;
    private ErrorTrapReviews errorTrapReviews;
    private WritingCriterionReviews criterionReviews;
    private ReviewItemRepository reviews;
    private HumanReviewOutcomeRepository outcomes;
    private ObjectMapper json;
    private InMemoryCountedPrompts counted;
    private ApplyHumanReviewResultUseCase useCase;

    @BeforeEach
    void setUp() {
        counted = new InMemoryCountedPrompts();
        lock = mock(LearnerLock.class);
        essays = mock(WritingSubmissionRepository.class);
        requests = mock(HumanReviewRequestRepository.class);
        attempts = mock(PracticeAttemptRepository.class);
        content = mock(LearningContentClient.class);
        traps = mock(ErrorTrapCatalog.class);
        access = mock(LessonAccess.class);
        evidence = mock(KnowledgeEvidenceRepository.class);
        profiles = mock(MasteryProfileUpdater.class);
        errorTrapReviews = mock(ErrorTrapReviews.class);
        criterionReviews = mock(WritingCriterionReviews.class);
        reviews = mock(ReviewItemRepository.class);
        outcomes = mock(HumanReviewOutcomeRepository.class);
        json = new ObjectMapper();
        useCase = new ApplyHumanReviewResultUseCase(lock, essays, requests, attempts, content, TopicCatalog.direct(content), traps, access, evidence,
                profiles, errorTrapReviews, criterionReviews, reviews, outcomes, InMemoryCountedPrompts.countingOver(counted),
                json, mock(PlatformTransactionManager.class), 2);
        // The essay under review is the one that counts for its prompt, as when the AI graded it first.
        counted.claim(LEARNER, QUESTION, CountedPrompt.Source.LESSON, ESSAY, NOW);

        WritingSubmission essay = WritingSubmission.start(ESSAY, LEARNER, LESSON, BLOCK, UUID.randomUUID(),
                "A learner essay of sixty words or so.", 60, prompt(), 3, Instant.parse("2026-11-05T00:00:00Z"));
        when(essays.findOwned(ESSAY, LEARNER)).thenReturn(Optional.of(essay));
        when(requests.findReviewId(ESSAY)).thenReturn(Optional.of(REVIEW));
        when(content.getActiveRubric("TASK_2")).thenReturn(new LearningContentClient.Rubric("IELTS_WRITING_TASK_2",
                "TASK_2", 1, null, List.of(
                new LearningContentClient.RubricCriterion("TR", "Task response", "", 1, List.of(), TR),
                new LearningContentClient.RubricCriterion("CC", "Coherence", "", 2, List.of(), CC)), List.of()));
        when(content.activeErrorTypes()).thenReturn(List.of(
                new LearningContentClient.ErrorType("LINKER_MISUSE", "Linker", "COHERENCE", 1, "Use the right linker")));
        when(traps.load()).thenReturn(new com.ieltspath.learning.domain.mastery.vo.ErrorTraps(Map.of("LINKER_MISUSE", TRAP_LINKER),
                Map.of(TRAP_LINKER, PARENT_LINKER), Map.of()));
        when(access.knownKnowledgePoints(eq(LEARNER), anyCollection())).thenAnswer(invocation ->
                new HashSet<UUID>(invocation.<Collection<UUID>>getArgument(1)));
        when(outcomes.studyPointsOf(ESSAY)).thenReturn(Optional.empty());
        when(reviews.findPending(LEARNER)).thenReturn(List.of());
        when(content.getTopicSequence()).thenReturn(List.of());
    }

    @Test
    void aCriterionTheExaminerFindsWeakIsOfferedForPromotionOfItsWaitingReviewAndAPassedOneIsNot() {
        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0")),
                new HumanReviewResult.Criterion("taskResponse", new BigDecimal("6.5"))), List.of()));

        ArgumentCaptor<Collection<UUID>> weak = captorOf(Collection.class);
        verify(reviews).promoteCriterionReviewsToBlocking(eq(LEARNER), weak.capture(), eq(ESSAY));
        assertEquals(Set.of(CC), new HashSet<>(weak.getValue()));
    }

    @Test
    void aCriterionTheExaminerPassesClosesItsOptionalReviewAndAFailedOneIsNotClosed() {
        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0")),
                new HumanReviewResult.Criterion("taskResponse", new BigDecimal("6.5"))), List.of()));

        ArgumentCaptor<Collection<UUID>> passed = captorOf(Collection.class);
        verify(reviews).closeOptionalCriterionReviews(eq(LEARNER), passed.capture());
        assertEquals(Set.of(TR), new HashSet<>(passed.getValue()));
    }

    @Test
    void theExaminersBandsReplaceTheAiAndTheMarkedErrorIsCountedOnce() throws Exception {
        when(evidence.removeWritingEvidence(eq(LEARNER), anyCollection())).thenReturn(Set.of(CC));

        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0")),
                new HumanReviewResult.Criterion("taskResponse", new BigDecimal("6.5"))),
                List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 2))));

        ArgumentCaptor<Collection<UUID>> removed = captorOf(Collection.class);
        verify(evidence).removeWritingEvidence(eq(LEARNER), removed.capture());
        assertTrue(removed.getValue().contains(LessonEvidenceReference.forWriting(ESSAY, CC)),
                "the AI's criterion evidence for this essay is the one replaced");

        ArgumentCaptor<List<KnowledgeEvidence>> appended = captorOf(List.class);
        verify(evidence).append(eq(LEARNER), appended.capture());
        assertTrue(appended.getValue().contains(KnowledgeEvidence.of(CC, false, EvidenceSource.HUMAN_REVIEW,
                LessonEvidenceReference.forHumanReview(REVIEW, CC)).forQuestion(QV)),
                "the examiner's evidence names the question version it judged");
        assertTrue(appended.getValue().contains(KnowledgeEvidence.of(TR, true, EvidenceSource.HUMAN_REVIEW,
                LessonEvidenceReference.forHumanReview(REVIEW, TR)).forQuestion(QV)));
        assertTrue(appended.getValue().contains(KnowledgeEvidence.of(TRAP_LINKER, false, EvidenceSource.ERROR_TRAP,
                LessonEvidenceReference.forHumanReview(REVIEW, TRAP_LINKER)).forQuestion(QV)),
                "one trap wrong answer per marked code");
        assertEquals(3, appended.getValue().size());
        verify(profiles).rebuild(eq(LEARNER), any(Collection.class));

        ArgumentCaptor<Collection<ErrorTrapReviews.MarkedErrorTrap>> marked = captorOf(Collection.class);
        verify(errorTrapReviews).plan(eq(LEARNER), eq(LESSON), marked.capture());
        assertEquals(List.of(new ErrorTrapReviews.MarkedErrorTrap("LINKER_MISUSE", TRAP_LINKER, 2)), List.copyOf(marked.getValue()));
        verify(criterionReviews).createWithAvailability(eq(LEARNER), eq(LESSON),
                eq(List.of(new FailedWritingCriterion(CC, "DEMO_WRITING_CRITERION_CC", new BigDecimal("5.0"), ESSAY))), eq(2),
                any());

        ArgumentCaptor<String> stored = captorOf(String.class);
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), stored.capture(), any(), anyBoolean());
        JsonNode points = json.readTree(stored.getValue());
        assertEquals("ERROR_CODE", points.get(0).get("kind").asText());
        assertEquals(2, points.get(0).get("count").asInt());
        assertEquals("CRITERION", points.get(1).get("kind").asText());
        assertEquals("CC", points.get(1).get("criterionCode").asText());
        assertEquals(5.0, points.get(1).get("band").asDouble());
        assertFalse(stored.getValue().contains("A learner essay"), "study points carry no essay text");
    }

    @Test
    void theErrorReviewsTakeTheSharedLimitSoCriterionReviewsGetTheRest() {
        when(evidence.removeWritingEvidence(eq(LEARNER), anyCollection())).thenReturn(Set.of());
        when(errorTrapReviews.createPlanned(eq(LEARNER), anyCollection(), eq(2))).thenReturn(1);

        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))),
                List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 1))));

        verify(criterionReviews).createWithAvailability(eq(LEARNER), eq(LESSON), any(Collection.class), eq(1), any());
    }

    @Test
    void anEssayOfThePracticeLibraryShowsStudyPointsButMovesNoMastery() throws Exception {
        WritingSubmission free = WritingSubmission.startFreeForExaminer(ESSAY, LEARNER, UUID.randomUUID(),
                "A learner essay of sixty words or so.", 60, prompt(), Instant.parse("2026-11-05T00:00:00Z"));
        when(essays.findOwned(ESSAY, LEARNER)).thenReturn(Optional.of(free));

        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))),
                List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 2))));

        verify(evidence, never()).removeWritingEvidence(any(), anyCollection());
        verify(evidence, never()).append(any(), anyList());
        verify(profiles, never()).rebuild(any(), any(Collection.class));
        verify(errorTrapReviews, never()).plan(any(), any(), anyCollection());
        verify(errorTrapReviews, never()).createPlanned(any(), anyCollection(), anyInt());
        verify(criterionReviews, never()).createWithAvailability(any(), any(), anyCollection(), anyInt(), any());

        ArgumentCaptor<String> stored = captorOf(String.class);
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), stored.capture(), any(), anyBoolean());
        JsonNode points = json.readTree(stored.getValue());
        assertEquals("ERROR_CODE", points.get(0).get("kind").asText());
        assertEquals(2, points.get(0).get("count").asInt());
        assertEquals("CRITERION", points.get(1).get("kind").asText());
        assertEquals("CC", points.get(1).get("criterionCode").asText());
    }

    @Test
    void aRepeatedEventChangesNothing() {
        when(outcomes.studyPointsOf(ESSAY)).thenReturn(Optional.of("[]"));

        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))),
                List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 1))));

        verify(content, never()).getActiveRubric(any());
        verify(lock, never()).lock(any());

        verify(evidence, never()).removeWritingEvidence(any(), anyCollection());
        verify(evidence, never()).append(any(), anyList());
        verify(errorTrapReviews, never()).plan(any(), any(), anyCollection());
        verify(errorTrapReviews, never()).createPlanned(any(), anyCollection(), anyInt());
        verify(outcomes, never()).insertIfAbsent(any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void anUnapprovedCodeIsNeitherCountedNorShown() throws Exception {
        when(content.activeErrorTypes()).thenReturn(List.of());

        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("6.5"))),
                List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 3))));

        ArgumentCaptor<List<KnowledgeEvidence>> appended = captorOf(List.class);
        verify(evidence).append(eq(LEARNER), appended.capture());
        assertTrue(appended.getValue().stream().noneMatch(item -> item.equals(
                KnowledgeEvidence.of(TRAP_LINKER, false, EvidenceSource.ERROR_TRAP,
                        LessonEvidenceReference.forHumanReview(REVIEW, TRAP_LINKER)).forQuestion(QV))));
        ArgumentCaptor<String> stored = captorOf(String.class);
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), stored.capture(), any(), anyBoolean());
        assertFalse(stored.getValue().contains("ERROR_CODE"));
    }

    @Test
    void aContentOutageWritesNothing() {
        when(content.getActiveRubric("TASK_2")).thenThrow(new IllegalStateException("content is down"));

        assertThrows(IllegalStateException.class, () -> useCase.execute(result(
                List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))),
                List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 1)))));

        verify(lock, never()).lock(any());
        verify(evidence, never()).removeWritingEvidence(any(), anyCollection());
        verify(evidence, never()).append(any(), anyList());
        verify(outcomes, never()).insertIfAbsent(any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void anEssayThatIsNotTheLearnersIsRefused() {
        when(essays.findOwned(ESSAY, LEARNER)).thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class, () -> useCase.execute(result(List.of(), List.of())));

        verify(evidence, never()).append(any(), anyList());
    }

    @Test
    void aReviewThatWasNotAskedForTheEssayIsRefused() {
        when(requests.findReviewId(ESSAY)).thenReturn(Optional.of(id(99)));

        assertThrows(IllegalArgumentException.class, () -> useCase.execute(result(List.of(), List.of())));

        verify(evidence, never()).append(any(), anyList());
    }

    @Test
    void theStudyPointsNameTheGrammarPointAndTheReviewThatWasMadeForIt() throws Exception {
        when(content.getTopicSequence()).thenReturn(List.of(new LearningContentClient.Topic(id(50), "T", "Topic", 1,
                List.of(new LearningContentClient.KnowledgePoint(PARENT_LINKER, "DEMO_WRITING_LINKING", "Linking words",
                        "CONCEPT", "WRITING", "", true, null, null, null, null)))));
        // The optional review made for the marked error is pending by the time the study points are read.
        when(reviews.findPending(LEARNER)).thenReturn(List.of(new PendingReview(id(77), LESSON, PARENT_LINKER,
                null, false, "ERROR_PATTERN")));

        useCase.execute(result(List.of(), List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 1))));

        ArgumentCaptor<String> stored = captorOf(String.class);
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), stored.capture(), any(), anyBoolean());
        JsonNode point = json.readTree(stored.getValue()).get(0);
        assertEquals(PARENT_LINKER.toString(), point.get("knowledgePointId").asText());
        assertEquals("DEMO_WRITING_LINKING", point.get("code").asText());
        assertEquals("Linking words", point.get("name").asText());
        assertEquals(id(77).toString(), point.get("reviewItemId").asText());
        assertEquals(PARENT_LINKER.toString(), point.get("practiceKnowledgePointId").asText());
    }

    // ---- a short writing answer: judged against its checklist, no rubric, no band ----

    private static final UUID OVERVIEW_KP = id(40), DATA_KP = id(41);

    @Test
    void longTaskJudgmentsReplacePromptEvidenceAndTheFifthPointUsesTheOverallPass() throws Exception {
        var points = List.of(OVERVIEW_KP, DATA_KP, TR, id(42), id(43));
        var prompt = new EssayPrompt(QV, "Discuss both views.", "TASK_2", 250, new BigDecimal("6.0"),
                null, null, List.of(), points, QUESTION);
        when(essays.findOwned(ESSAY, LEARNER)).thenReturn(Optional.of(WritingSubmission.start(ESSAY, LEARNER,
                LESSON, BLOCK, UUID.randomUUID(), "A learner essay.", 60, prompt, 3, NOW)));
        useCase.execute(taskResult(Map.of(OVERVIEW_KP, "FAIL", DATA_KP, "PASS", TR, "FAIL", id(42), "PASS")));

        ArgumentCaptor<List<KnowledgeEvidence>> written = captorOf(List.class);
        verify(evidence).append(eq(LEARNER), written.capture());
        for (UUID point : points) {
            assertTrue(written.getValue().contains(KnowledgeEvidence.of(point, !point.equals(OVERVIEW_KP),
                    EvidenceSource.HUMAN_REVIEW, LessonEvidenceReference.forHumanReview(REVIEW, point)).forQuestion(QV)),
                    "explicit judgment wins over overall pass, but a criterion wins over a task judgment: " + point);
        }
        ArgumentCaptor<Collection<UUID>> removed = captorOf(Collection.class);
        verify(evidence).removeWritingEvidence(eq(LEARNER), removed.capture());
        assertTrue(points.stream().allMatch(point -> removed.getValue().contains(LessonEvidenceReference.forWriting(ESSAY, point))));
        ArgumentCaptor<Collection<FailedWritingCriterion>> failed = captorOf(Collection.class);
        verify(criterionReviews).createWithAvailability(eq(LEARNER), eq(LESSON), failed.capture(), eq(2), any());
        assertEquals(List.of(OVERVIEW_KP), failed.getValue().stream().map(FailedWritingCriterion::knowledgePointId).toList());
    }

    @Test
    void aTaskPointOutsideTheFrozenPromptIsRefusedBeforeAnyWrite() throws Exception {
        var result = taskResult(Map.of(OVERVIEW_KP, "FAIL"));
        assertThrows(IllegalArgumentException.class, () -> useCase.execute(result));
        verify(lock, never()).lock(any());
        verify(evidence, never()).append(any(), anyList());
    }

    private HumanReviewResult taskResult(Map<UUID, String> judgments) throws Exception {
        var event = json.valueToTree(result(List.of(new HumanReviewResult.Criterion("taskResponse", new BigDecimal("6.5")),
                new HumanReviewResult.Criterion("coherence", new BigDecimal("6.5"))), List.of()));
        ((com.fasterxml.jackson.databind.node.ObjectNode) event).put("eventType", "assessment.human-review-completed.v1")
                .set("taskPoints", json.valueToTree(judgments.entrySet().stream()
                        .map(entry -> Map.of("code", entry.getKey().toString(), "judgment", entry.getValue())).toList()));
        return new com.ieltspath.learning.infrastructure.messaging.HumanReviewCompletedParser(json)
                .parse(json.writeValueAsBytes(event));
    }

    @Test
    void shortFailedPointsCreateReviewsAndPassedPointsCloseOptionalReviews() {
        theEssayIsShort(true);
        useCase.execute(shortResult(marks("PASS", "PASS", "FAIL"), List.of()));
        ArgumentCaptor<Collection<FailedWritingCriterion>> failed = captorOf(Collection.class);
        verify(criterionReviews).writingAvailabilityOf(eq(LEARNER), failed.capture());
        assertEquals(List.of(DATA_KP), failed.getValue().stream().map(FailedWritingCriterion::knowledgePointId).toList());
        assertEquals(null, failed.getValue().iterator().next().band());
        verify(reviews).promoteCriterionReviewsToBlocking(LEARNER, Set.of(DATA_KP), ESSAY);
        verify(reviews).closeOptionalCriterionReviews(LEARNER, List.of(OVERVIEW_KP));
        verify(criterionReviews).createWithAvailability(eq(LEARNER), eq(LESSON), eq(failed.getValue()), eq(2), any());
    }

    private static EssayPrompt shortPrompt(boolean withPoints) {
        return new EssayPrompt(QV, "Describe the chart.", "SHORT", 20, null, null, null, List.of(),
                List.of(OVERVIEW_KP, DATA_KP), QUESTION, "PARAGRAPH", 80, List.of(
                new EssayPrompt.ChecklistItem("OV_TREND", withPoints ? OVERVIEW_KP : null, "States the trend"),
                new EssayPrompt.ChecklistItem("OV_COMPARE", withPoints ? OVERVIEW_KP : null, "Compares two groups"),
                new EssayPrompt.ChecklistItem("DATA_FIG", withPoints ? DATA_KP : null, "Reports a figure")));
    }

    private void theEssayIsShort(boolean withPoints) {
        WritingSubmission essay = WritingSubmission.start(ESSAY, LEARNER, LESSON, BLOCK, UUID.randomUUID(),
                "The chart shows that sales rose sharply.", 30, shortPrompt(withPoints), 3, NOW);
        when(essays.findOwned(ESSAY, LEARNER)).thenReturn(Optional.of(essay));
    }

    private static HumanReviewResult shortResult(List<HumanReviewResult.ChecklistMark> checklist,
                                                 List<HumanReviewResult.ErrorCount> errors) {
        return new HumanReviewResult(id(90), LEARNER, REVIEW, ESSAY, List.of(), errors, checklist);
    }

    private static List<HumanReviewResult.ChecklistMark> marks(String overview, String compare, String data) {
        return List.of(new HumanReviewResult.ChecklistMark("OV_TREND", overview),
                new HumanReviewResult.ChecklistMark("OV_COMPARE", compare),
                new HumanReviewResult.ChecklistMark("DATA_FIG", data));
    }

    @Test
    void aShortReviewIsEvidencePerKnowledgePointReplacesTheAisAndNeverReadsARubric() throws Exception {
        theEssayIsShort(true);
        when(evidence.removeWritingEvidence(eq(LEARNER), anyCollection())).thenReturn(Set.of(OVERVIEW_KP));

        useCase.execute(shortResult(marks("PASS", "PASS", "FAIL"), List.of()));

        verify(content, never()).getActiveRubric(any());
        ArgumentCaptor<Collection<UUID>> removed = captorOf(Collection.class);
        verify(evidence).removeWritingEvidence(eq(LEARNER), removed.capture());
        assertTrue(removed.getValue().containsAll(List.of(LessonEvidenceReference.forWriting(ESSAY, OVERVIEW_KP),
                LessonEvidenceReference.forWriting(ESSAY, DATA_KP))),
                "the AI's evidence for every point of the question is replaced, not only a criterion's");
        ArgumentCaptor<List<KnowledgeEvidence>> appended = captorOf(List.class);
        verify(evidence).append(eq(LEARNER), appended.capture());
        assertEquals(Set.of(
                KnowledgeEvidence.of(OVERVIEW_KP, true, EvidenceSource.HUMAN_REVIEW,
                        LessonEvidenceReference.forHumanReview(REVIEW, OVERVIEW_KP)).forQuestion(QV),
                KnowledgeEvidence.of(DATA_KP, false, EvidenceSource.HUMAN_REVIEW,
                        LessonEvidenceReference.forHumanReview(REVIEW, DATA_KP)).forQuestion(QV)),
                new HashSet<>(appended.getValue()), "one point judged by its items: all PASS is correct, any FAIL is wrong");
        assertEquals(2, appended.getValue().size());
        verify(profiles).rebuild(eq(LEARNER), any(Collection.class));
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), anyString(), isNull(), eq(false));
    }

    @Test
    void aFailedItemBecomesAStudyPointOfItsKnowledgePoint() throws Exception {
        theEssayIsShort(true);

        useCase.execute(shortResult(marks("PASS", "PASS", "FAIL"), List.of()));

        ArgumentCaptor<String> stored = captorOf(String.class);
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), stored.capture(), isNull(), anyBoolean());
        JsonNode points = json.readTree(stored.getValue());
        assertEquals(1, points.size());
        assertEquals("KNOWLEDGE_POINT", points.get(0).get("kind").asText());
        assertEquals(DATA_KP.toString(), points.get(0).get("knowledgePointId").asText());
        assertFalse(stored.getValue().contains("The chart shows"), "study points carry no essay text");
    }

    @Test
    void aShortAnswerWithEveryItemPassedHasPassedAndHasNoBand() {
        theEssayIsShort(true);

        useCase.execute(shortResult(marks("PASS", "PASS", "PASS"), List.of()));

        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), anyString(), isNull(), eq(true));
    }

    @Test
    void theMarkedErrorsOfAShortReviewKeepTheirTraps() {
        theEssayIsShort(true);

        useCase.execute(shortResult(marks("PASS", "PASS", "PASS"), List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 2))));

        ArgumentCaptor<List<KnowledgeEvidence>> appended = captorOf(List.class);
        verify(evidence).append(eq(LEARNER), appended.capture());
        assertTrue(appended.getValue().contains(KnowledgeEvidence.of(TRAP_LINKER, false, EvidenceSource.ERROR_TRAP,
                LessonEvidenceReference.forHumanReview(REVIEW, TRAP_LINKER)).forQuestion(QV)));
        ArgumentCaptor<Collection<ErrorTrapReviews.MarkedErrorTrap>> marked = captorOf(Collection.class);
        verify(errorTrapReviews).plan(eq(LEARNER), eq(LESSON), marked.capture());
        assertEquals(List.of(new ErrorTrapReviews.MarkedErrorTrap("LINKER_MISUSE", TRAP_LINKER, 2)), List.copyOf(marked.getValue()));
    }

    @Test
    void aShortReviewOfARevisionIsFeedbackOnlyAndWritesNoEvidence() throws Exception {
        theEssayIsShort(true);
        counted.release(LEARNER, ESSAY);
        counted.claim(LEARNER, QUESTION, CountedPrompt.Source.LESSON, OTHER_ESSAY, NOW);

        useCase.execute(shortResult(marks("PASS", "FAIL", "FAIL"), List.of()));

        verify(evidence, never()).removeWritingEvidence(any(), anyCollection());
        verify(evidence, never()).append(any(), anyList());
        verify(profiles, never()).rebuild(any(), any(Collection.class));
        assertEquals(OTHER_ESSAY, counted.find(LEARNER, QUESTION).orElseThrow().submissionRef());
        ArgumentCaptor<String> stored = captorOf(String.class);
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), stored.capture(), isNull(), eq(false));
        assertEquals(2, json.readTree(stored.getValue()).size(), "the learner still reads what to study");
    }

    @Test
    void aShortAnswerWhoseItemsHaveNoKnowledgePointWritesNothingAndDoesNotKeepThePrompt() {
        theEssayIsShort(false);
        counted.release(LEARNER, ESSAY);

        useCase.execute(shortResult(marks("PASS", "PASS", "FAIL"), List.of()));

        verify(evidence).append(eq(LEARNER), eq(List.of()));
        assertTrue(counted.find(LEARNER, QUESTION).isEmpty(), "a later essay on the prompt can still count");
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), anyString(), isNull(), eq(false));
    }

    @Test
    void aChecklistThatIsNotTheItemsOfTheStoredPromptIsRefusedAndNothingIsWritten() {
        theEssayIsShort(true);
        List<List<HumanReviewResult.ChecklistMark>> wrong = List.of(
                List.of(new HumanReviewResult.ChecklistMark("OV_TREND", "PASS"),
                        new HumanReviewResult.ChecklistMark("OV_COMPARE", "PASS")),
                List.of(new HumanReviewResult.ChecklistMark("OV_TREND", "PASS"),
                        new HumanReviewResult.ChecklistMark("OV_COMPARE", "PASS"),
                        new HumanReviewResult.ChecklistMark("MADE_UP", "PASS")),
                List.of(new HumanReviewResult.ChecklistMark("OV_TREND", "PASS"),
                        new HumanReviewResult.ChecklistMark("OV_COMPARE", "PASS"),
                        new HumanReviewResult.ChecklistMark("DATA_FIG", "PASS"),
                        new HumanReviewResult.ChecklistMark("MADE_UP", "PASS")));

        for (List<HumanReviewResult.ChecklistMark> checklist : wrong) {
            assertThrows(IllegalArgumentException.class, () -> useCase.execute(shortResult(checklist, List.of())));
        }

        verify(lock, never()).lock(any());
        verify(evidence, never()).removeWritingEvidence(any(), anyCollection());
        verify(evidence, never()).append(any(), anyList());
        verify(outcomes, never()).insertIfAbsent(any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void aShortEssayNeedsAChecklistAndOnlyAShortEssayTakesOne() {
        theEssayIsShort(true);
        assertThrows(IllegalArgumentException.class,
                () -> useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))),
                        List.of())));

        when(essays.findOwned(ESSAY, LEARNER)).thenReturn(Optional.of(WritingSubmission.start(ESSAY, LEARNER, LESSON, BLOCK,
                UUID.randomUUID(), "A learner essay of sixty words or so.", 60, prompt(), 3, NOW)));
        assertThrows(IllegalArgumentException.class, () -> useCase.execute(shortResult(marks("PASS", "PASS", "PASS"), List.of())));

        verify(evidence, never()).append(any(), anyList());
        verify(outcomes, never()).insertIfAbsent(any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void everyContentReadOfAShortReviewHappensBeforeTheLearnerIsLocked() {
        theEssayIsShort(true);

        useCase.execute(shortResult(marks("PASS", "PASS", "PASS"), List.of()));

        var order = inOrder(content, lock);
        order.verify(content).activeErrorTypes();
        order.verify(lock).lock(LEARNER);
        verify(content, never()).getActiveRubric(any());
    }

    private static HumanReviewResult result(List<HumanReviewResult.Criterion> criteria,
                                            List<HumanReviewResult.ErrorCount> errors) {
        return new HumanReviewResult(id(90), LEARNER, REVIEW, ESSAY, criteria, errors);
    }

    private static EssayPrompt prompt() {
        return new EssayPrompt(QV, "Discuss both views.", "TASK_2", 250, new BigDecimal("6.0"), null, null, List.of(),
                List.of(CC), QUESTION);
    }

    private static UUID id(int suffix) {
        return UUID.fromString("50000000-0000-4000-8000-" + String.format("%012d", suffix));
    }

    /** A captor typed by its use site; Mockito only offers raw captors for generic parameters. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> ArgumentCaptor<T> captorOf(Class<?> type) {
        return (ArgumentCaptor) ArgumentCaptor.forClass(type);
    }

    @Test
    void everyContentReadHappensBeforeTheLearnerIsLocked() {
        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))),
                List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 1))));

        var order = inOrder(content, lock);
        order.verify(content).getActiveRubric("TASK_2");
        order.verify(content).activeErrorTypes();
        order.verify(lock).lock(LEARNER);
    }

    @Test
    void theExaminersOverallBandAndPassAreKeptWithTheReview() {
        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0")),
                new HumanReviewResult.Criterion("taskResponse", new BigDecimal("6.5"))), List.of()));

        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), anyString(),
                eq(new BigDecimal("6.0")), eq(true));
    }

    @Test
    void aMeanBelowThePassBandIsRecordedAsNotPassed() {
        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0")),
                new HumanReviewResult.Criterion("taskResponse", new BigDecimal("5.0"))), List.of()));

        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), anyString(),
                eq(new BigDecimal("5.0")), eq(false));
    }

    @Test
    void anExaminersResultOnARevisionOfTheCountedEssayIsFeedbackOnly() throws Exception {
        counted.release(LEARNER, ESSAY);
        counted.claim(LEARNER, QUESTION, CountedPrompt.Source.LESSON, OTHER_ESSAY, NOW);

        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0")),
                new HumanReviewResult.Criterion("taskResponse", new BigDecimal("6.5"))),
                List.of(new HumanReviewResult.ErrorCount("LINKER_MISUSE", 2))));

        verify(evidence, never()).removeWritingEvidence(any(), anyCollection());
        verify(evidence, never()).append(any(), anyList());
        verify(profiles, never()).rebuild(any(), any(Collection.class));
        verify(reviews, never()).promoteCriterionReviewsToBlocking(any(), any(), any());
        verify(reviews, never()).closeOptionalCriterionReviews(any(), anyCollection());
        verify(errorTrapReviews, never()).createPlanned(any(), anyCollection(), anyInt());
        verify(criterionReviews, never()).createWithAvailability(any(), any(), anyCollection(), anyInt(), any());
        assertEquals(OTHER_ESSAY, counted.find(LEARNER, QUESTION).orElseThrow().submissionRef(),
                "the prompt stays with the essay that counted first");

        ArgumentCaptor<String> stored = captorOf(String.class);
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), stored.capture(), any(), anyBoolean());
        JsonNode points = json.readTree(stored.getValue());
        assertEquals("ERROR_CODE", points.get(0).get("kind").asText());
        assertEquals("CRITERION", points.get(1).get("kind").asText());
    }

    @Test
    void aPracticeEssaySentStraightToAnExaminerCountsWhenItsPromptWasNotCountedYet() {
        counted.release(LEARNER, ESSAY);
        UUID attempt = id(30);
        WritingSubmission practice = WritingSubmission.startPracticeForExaminer(ESSAY, LEARNER, LESSON, attempt,
                UUID.randomUUID(), "A learner essay of sixty words or so.", 60, prompt(), NOW);
        when(essays.findOwned(ESSAY, LEARNER)).thenReturn(Optional.of(practice));

        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))), List.of()));

        ArgumentCaptor<List<KnowledgeEvidence>> appended = captorOf(List.class);
        verify(evidence).append(eq(LEARNER), appended.capture());
        assertEquals(List.of(KnowledgeEvidence.of(CC, false, EvidenceSource.HUMAN_REVIEW,
                LessonEvidenceReference.forHumanReview(REVIEW, CC)).forQuestion(QV)), appended.getValue());
        verify(evidence, never()).removeWritingEvidence(any(), anyCollection());
        CountedPrompt holder = counted.find(LEARNER, QUESTION).orElseThrow();
        assertEquals(ESSAY, holder.submissionRef());
        assertEquals(CountedPrompt.Source.PRACTICE, holder.source());
    }

    @Test
    void aSecondEssayOfTheSamePromptReviewedAfterTheFirstWasCountedWritesNoEvidence() {
        counted.release(LEARNER, ESSAY);
        WritingSubmission second = WritingSubmission.start(OTHER_ESSAY, LEARNER, LESSON, BLOCK, UUID.randomUUID(),
                "Another essay of sixty words or so.", 60, prompt(), 3, NOW);
        when(essays.findOwned(OTHER_ESSAY, LEARNER)).thenReturn(Optional.of(second));
        when(requests.findReviewId(OTHER_ESSAY)).thenReturn(Optional.of(OTHER_REVIEW));
        when(outcomes.studyPointsOf(OTHER_ESSAY)).thenReturn(Optional.empty());
        var criteria = List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0")));

        useCase.execute(result(criteria, List.of()));
        useCase.execute(new HumanReviewResult(id(91), LEARNER, OTHER_REVIEW, OTHER_ESSAY, criteria, List.of()));

        verify(evidence, org.mockito.Mockito.times(1)).append(eq(LEARNER), anyList());
        assertEquals(ESSAY, counted.find(LEARNER, QUESTION).orElseThrow().submissionRef());
        verify(outcomes).insertIfAbsent(eq(OTHER_REVIEW), eq(LEARNER), eq(OTHER_ESSAY), anyString(), any(), anyBoolean());
    }

    @Test
    void anEssayWhosePromptHasNoQuestionIdNeverCounts() {
        counted.release(LEARNER, ESSAY);
        EssayPrompt unidentified = new EssayPrompt(QV, "Discuss both views.", "TASK_2", 250, new BigDecimal("6.0"), null,
                null, List.of(), List.of(CC));
        WritingSubmission legacy = WritingSubmission.start(ESSAY, LEARNER, LESSON, BLOCK, UUID.randomUUID(),
                "A learner essay of sixty words or so.", 60, unidentified, 3, NOW);
        when(essays.findOwned(ESSAY, LEARNER)).thenReturn(Optional.of(legacy));

        useCase.execute(result(List.of(new HumanReviewResult.Criterion("coherence", new BigDecimal("5.0"))), List.of()));

        verify(evidence, never()).append(any(), anyList());
        verify(outcomes).insertIfAbsent(eq(REVIEW), eq(LEARNER), eq(ESSAY), anyString(), any(), anyBoolean());
    }
}
