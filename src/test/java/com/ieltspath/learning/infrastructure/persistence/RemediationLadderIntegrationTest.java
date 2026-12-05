package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.review.command.SubmitReviewCommand;
import com.ieltspath.learning.application.review.result.ReviewResult;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient.*;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.clearInvocations;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.curriculum.usecase.SubmitLessonExerciseUseCase;
import com.ieltspath.learning.application.practice.usecase.StartPracticeAttemptUseCase;
import com.ieltspath.learning.application.practice.usecase.SubmitPracticeAttemptUseCase;
import com.ieltspath.learning.application.review.usecase.GetReviewBasketUseCase;
import com.ieltspath.learning.application.review.usecase.GetReviewUseCase;
import com.ieltspath.learning.application.review.usecase.SubmitReviewUseCase;
import com.ieltspath.learning.application.review.usecase.SubmitTheoryCheckUseCase;

@SpringBootTest(properties = {
        "spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.open-in-view=false",
        "management.health.rabbit.enabled=false", "app.auth.internal-jwt-issuer=urn:code-base:api-gateway"
})
@Testcontainers(disabledWithoutDocker = true)
class RemediationLadderIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("learning_db").withPassword(UUID.randomUUID().toString());
    private static final byte[] KEY = new byte[32];
    static { new SecureRandom().nextBytes(KEY); }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(KEY));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired RefreshLearningTopicsUseCase topics;
    @Autowired SubmitLessonExerciseUseCase exercise;
    @Autowired StartPracticeAttemptUseCase start;
    @Autowired SubmitPracticeAttemptUseCase practice;
    @Autowired GetReviewUseCase getReview;
    @Autowired GetReviewBasketUseCase basket;
    @Autowired SubmitReviewUseCase submitReview;
    @Autowired SubmitTheoryCheckUseCase theoryCheck;
    @MockitoBean LearningContentClient content;

    private final UUID topic = UUID.randomUUID();
    private final UUID lesson = UUID.randomUUID();
    private final UUID block = UUID.randomUUID();
    private final UUID kpA = UUID.randomUUID();
    private final UUID kpB = UUID.randomUUID();
    private final UUID lessonQuestionA = UUID.randomUUID();
    private final UUID lessonQuestionB = UUID.randomUUID();
    private final Map<UUID, PackageVersion> versions = new LinkedHashMap<>();

    @BeforeEach
    void stubContent() {
        when(content.getTopicSequence()).thenReturn(List.of(new Topic(topic, "READ", "Reading", 1, null,
                List.of(new KnowledgePoint(kpA, "A", "A", "PROCEDURE", "READING", "", true),
                        new KnowledgePoint(kpB, "B", "B", "PROCEDURE", "READING", "", true)),
                LearningSkill.READING, true)));
        when(content.getTopicLessons(topic)).thenReturn(List.of(new LessonSummary(lesson, topic, "L1", "Lesson",
                null, 1, List.of(kpA, kpB), List.of(block))));
        when(content.getLesson(lesson)).thenReturn(new Lesson(lesson, topic, "L1", "Lesson", null, 1,
                List.of(kpA, kpB), List.of(
                new Block(UUID.randomUUID(), "TEXT", 1, "Theory A", null, List.of(), List.of(), null, List.of(kpA)),
                new Block(UUID.randomUUID(), "TEXT", 2, "Theory B", null, List.of(), List.of(), null, List.of(kpB)),
                new Block(block, "EXERCISE", 3, null, null, List.of(), List.of(
                        lessonQuestion(lessonQuestionA, 1, kpA), lessonQuestion(lessonQuestionB, 2, kpB)),
                        "EXERCISE", List.of(kpA, kpB))), LearningSkill.READING));
        when(content.lessonPracticeSets(lesson)).thenAnswer(invocation -> versions.values().stream()
                .map(version -> new LessonPracticeSet(version.packageId(), version.packageVersionId(), "PS",
                        "Practice", 2, List.of(), null)).toList());
        when(content.topicPracticeSets(topic)).thenAnswer(invocation -> new TopicPracticeSets(List.of(
                new TopicPracticeSets.LessonSets(lesson, content.lessonPracticeSets(lesson)))));
        when(content.getPackageVersion(any())).thenAnswer(invocation -> versions.get(invocation.<UUID>getArgument(0)));
        when(content.practiceSetAvailability(anyList(), anyList(), eq(3))).thenReturn(Map.of(kpA, 2, kpB, 2));
        when(content.searchPracticeSets(any(), anyList(), eq(3), eq(1), any())).thenAnswer(invocation -> {
            List<UUID> excluded = invocation.getArgument(1);
            return versions.values().stream().filter(version -> !excluded.contains(version.packageId())).limit(1)
                    .map(version -> new PracticeSet(version.packageId(), version.packageVersionId(), "PS", 2, 2))
                    .toList();
        });
    }

    @Test
    void failedReviewSetLeadsToTheoryThenNewSetsAndEndsOnlyWhenNoUnrevealedPackageIsLeft() {
        UUID user = UUID.randomUUID();
        PackageVersion first = practiceSet(kpA, kpA, kpA, kpA, kpA);
        PackageVersion second = practiceSet(kpA, kpA);
        PackageVersion third = practiceSet(kpA, kpA);
        topics.execute(user);
        exercise.execute(user, lesson, block, answers(List.of(lessonQuestionA, lessonQuestionB), "A", "A"));

        var attempt = start.execute(user, lesson, first.packageId());
        var submitted = practice.execute(user, attempt.attemptId(), answers(items(first), "A", "A", "A", "B", "B"));
        assertEquals(1, submitted.reviewsCreated().size());
        assertEquals("PRACTICE", submitted.reviewsCreated().getFirst().stage());
        UUID reviewId = submitted.reviewsCreated().getFirst().reviewId();

        var withSet = getReview.execute(user, reviewId);
        assertEquals(second.packageId(), withSet.set().packageId());
        assertEquals("Look again", withSet.set().questions().getFirst().hint());
        assertTrue(withSet.quickCheck().isEmpty());

        var failed = submitReview.execute(user, reviewId, new SubmitReviewCommand(withSet.set().reviewSetId(),
                UUID.randomUUID(), answers(items(second), "A", "B").answers()));
        assertEquals("PENDING", failed.reviewStatus());
        assertEquals("THEORY", failed.stage());
        assertEquals(Boolean.TRUE, jdbc.queryForObject("SELECT blocking FROM review_items WHERE id = ?", Boolean.class, reviewId));
        assertEquals("A", failed.results().getFirst().correctAnswer());
        assertNotNull(failed.results().get(1).explanation());

        var theory = getReview.execute(user, reviewId);
        assertNull(theory.set());
        assertEquals(List.of("Theory A"), theory.theory());
        assertEquals("KNOWLEDGE_POINT", theory.theoryScope());
        assertEquals("SECOND_FAIL", theory.theoryReason());
        assertEquals(List.of(lessonQuestionA), theory.quickCheck().stream()
                .map(question -> question.questionVersionId()).toList());
        assertEquals("Lesson hint", theory.quickCheck().getFirst().hint());
        var blocked = assertThrows(LearningRequestException.class, () -> submitReview.execute(user, reviewId,
                new SubmitReviewCommand(withSet.set().reviewSetId(), UUID.randomUUID(),
                        answers(items(second), "A", "A").answers())));
        assertEquals("THEORY_REQUIRED", blocked.getCode());

        int evidenceBefore = count("kp_evidence");
        var check = new SubmitExerciseCommand(UUID.randomUUID(),
                List.of(new SubmitExerciseCommand.Answer(lessonQuestionA, "B")));
        var checked = theoryCheck.execute(user, reviewId, check);
        assertEquals("PRACTICE", checked.stage());
        assertEquals(0, checked.correct());
        assertEquals("Because A", checked.results().getFirst().explanation());
        assertEquals(checked, theoryCheck.execute(user, reviewId, check));
        assertEquals(evidenceBefore, count("kp_evidence"));

        var next = getReview.execute(user, reviewId);
        assertEquals(third.packageId(), next.set().packageId());
        clearInvocations(content);
        var failedAgain = submitReview.execute(user, reviewId, new SubmitReviewCommand(next.set().reviewSetId(),
                UUID.randomUUID(), answers(items(third), "B", "B").answers()));
        verify(content, org.mockito.Mockito.never()).lessonPracticeSets(any());
        assertEquals("PENDING", failedAgain.reviewStatus());
        assertEquals("PRACTICE", failedAgain.stage(), "only the first failed set sends the learner back to theory");

        // Every package has been revealed, so the review ends instead of leaving the learner stuck.
        var exhausted = getReview.execute(user, reviewId);
        assertEquals("SKIPPED", exhausted.reviewStatus());
        assertNull(exhausted.set());
        assertEquals(4, exhausted.maxFailedSets());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM review_items WHERE user_id = ? AND status = 'PENDING'",
                Integer.class, user));
    }

    @Test
    void aReviewRepeatsTheoryAndUnblocksAfterItsFourthFailedSet() {
        UUID user = UUID.randomUUID();
        PackageVersion first = practiceSet(kpA, kpA, kpA, kpA, kpA);
        PackageVersion second = practiceSet(kpA, kpA);
        PackageVersion third = practiceSet(kpA, kpA);
        PackageVersion fourth = practiceSet(kpA, kpA);
        PackageVersion fifth = practiceSet(kpA, kpA);
        topics.execute(user);
        exercise.execute(user, lesson, block, answers(List.of(lessonQuestionA, lessonQuestionB), "A", "A"));
        var attempt = start.execute(user, lesson, first.packageId());
        var submitted = practice.execute(user, attempt.attemptId(), answers(items(first), "A", "A", "A", "B", "B"));
        UUID reviewId = submitted.reviewsCreated().getFirst().reviewId();

        var setOne = getReview.execute(user, reviewId);
        assertEquals(second.packageId(), setOne.set().packageId());
        assertEquals("THEORY", submitReview.execute(user, reviewId, new SubmitReviewCommand(setOne.set().reviewSetId(),
                UUID.randomUUID(), answers(items(second), "B", "B").answers())).stage());
        // The page opens the questions at once without answering the quick check; that still moves on to practice.
        var skipped = theoryCheck.execute(user, reviewId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));
        assertEquals("PRACTICE", skipped.stage());
        assertEquals(0, skipped.total());
        assertTrue(skipped.results().isEmpty());

        var setTwo = getReview.execute(user, reviewId);
        assertEquals(third.packageId(), setTwo.set().packageId());
        var failedTwice = submitReview.execute(user, reviewId, new SubmitReviewCommand(setTwo.set().reviewSetId(),
                UUID.randomUUID(), answers(items(third), "B", "B").answers()));
        assertEquals("PENDING", failedTwice.reviewStatus());
        assertEquals("PRACTICE", failedTwice.stage());
        assertEquals(Boolean.TRUE, jdbc.queryForObject("SELECT blocking FROM review_items WHERE id = ?", Boolean.class, reviewId));

        var setThree = getReview.execute(user, reviewId);
        assertEquals(fourth.packageId(), setThree.set().packageId());
        assertEquals(4, setThree.maxFailedSets());
        clearInvocations(content);
        var failedThird = submitReview.execute(user, reviewId, new SubmitReviewCommand(setThree.set().reviewSetId(),
                UUID.randomUUID(), answers(items(fourth), "B", "B").answers()));
        verify(content, org.mockito.Mockito.never()).lessonPracticeSets(any());
        assertEquals("THEORY", failedThird.stage());
        assertEquals("REPEATED_FAIL", jdbc.queryForObject("SELECT theory_reason FROM review_items WHERE id = ?",
                String.class, reviewId));
        theoryCheck.execute(user, reviewId, new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        var setFour = getReview.execute(user, reviewId);
        assertEquals(fifth.packageId(), setFour.set().packageId());
        var unblocked = submitReview.execute(user, reviewId, new SubmitReviewCommand(setFour.set().reviewSetId(),
                UUID.randomUUID(), answers(items(fifth), "B", "B").answers()));
        assertEquals("PENDING", unblocked.reviewStatus());
        assertEquals(Boolean.FALSE, unblocked.blocking());
        assertEquals(Boolean.FALSE, jdbc.queryForObject("SELECT blocking FROM review_items WHERE id = ?",
                Boolean.class, reviewId));
        assertNotNull(jdbc.queryForObject("SELECT unblocked_at FROM review_items WHERE id = ?", java.sql.Timestamp.class,
                reviewId));
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM review_sets WHERE review_item_id = ? AND passed = FALSE",
                Integer.class, reviewId));
        var basketItems = basket.execute(user);
        assertTrue(java.util.stream.Stream.of(basketItems.consolidate(), basketItems.due(), basketItems.weak())
                .flatMap(Collection::stream)
                .anyMatch(item -> reviewId.equals(item.reviewId()) && "UNBLOCKED".equals(item.reason())));
    }

    @Test
    void getReviewStartsDiagnosisAfterTheSecondFailedSet() {
        UUID user = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        PackageVersion prerequisiteSet = practiceSet(kpB, kpB, kpB);
        when(content.prerequisites(List.of(kpA))).thenReturn(Map.of(kpA, List.of(kpB)));
        when(content.searchPracticeSets(eq(kpB), anyList(), eq(3), eq(6)))
                .thenReturn(List.of(new PracticeSet(prerequisiteSet.packageId(), prerequisiteSet.packageVersionId(),
                        "PS", 3, 3)));

        topics.execute(user);
        insertBlockingReviewWithFailedSets(user, reviewId, 2);

        var opened = getReview.execute(user, reviewId);

        assertEquals(ReviewResult.DIAGNOSING, opened.state());
        assertNotNull(opened.diagnosticSessionId());
        assertEquals("PROBING", jdbc.queryForObject("SELECT status FROM diagnostic_sessions WHERE id = ?",
                String.class, opened.diagnosticSessionId()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM diagnostic_probes WHERE session_id = ?",
                Integer.class, opened.diagnosticSessionId()));
    }

    /** The failed-set count is derived from answered, failed review sets, so the sets are inserted rather than a count. */
    private void insertBlockingReviewWithFailedSets(UUID user, UUID reviewId, int failedSets) {
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, stage, blocking, "
                        + "skill, trigger_kind) VALUES (?, ?, ?, ?, 'PENDING', 'PRACTICE', TRUE, 'READING', 'PRACTICE')",
                reviewId, user, kpA, lesson);
        for (int index = 0; index < failedSets; index++) {
            jdbc.update("INSERT INTO review_sets (id, review_item_id, user_id, package_id, package_version_id, "
                            + "submitted_at, passed, request_id, correct_count, total_count) "
                            + "VALUES (?, ?, ?, ?, ?, clock_timestamp(), FALSE, ?, 0, 3)",
                    UUID.randomUUID(), reviewId, user, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        }
    }

    @Test
    void getReviewRecordsAnEmptyConclusionOnceWhenThereAreNoPrerequisites() {
        UUID user = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        PackageVersion nextSet = practiceSet(kpA, kpA, kpA);
        topics.execute(user);
        insertBlockingReviewWithFailedSets(user, reviewId, 2);

        var opened = getReview.execute(user, reviewId);
        var openedAgain = getReview.execute(user, reviewId);

        assertEquals(nextSet.packageId(), opened.set().packageId());
        assertNull(opened.diagnosticSessionId());
        assertEquals(opened.set(), openedAgain.set());
        verify(content, times(1)).prerequisites(List.of(kpA));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM diagnostic_sessions WHERE root_review_id = ? "
                + "AND status = 'CONCLUDED' AND cardinality(conclusion_kp_ids) = 0 AND concluded_at IS NOT NULL",
                Integer.class, reviewId));
    }

    @Test
    void getReviewReplacesAnOpenSetWhenItsPackageIsNoLongerPublished() {
        UUID user = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        PackageVersion removed = practiceSet(kpA, kpA, kpA);
        PackageVersion replacement = practiceSet(kpA, kpA, kpA);
        topics.execute(user);
        insertBlockingReviewWithFailedSets(user, reviewId, 0);

        var first = getReview.execute(user, reviewId);
        assertEquals(removed.packageId(), first.set().packageId());
        versions.remove(removed.packageVersionId());
        when(content.getPackageVersion(removed.packageVersionId())).thenThrow(
                new LearningRequestException(404, "NOT_FOUND", "Package version was not found"));

        var reopened = getReview.execute(user, reviewId);

        assertEquals(replacement.packageId(), reopened.set().packageId());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM review_sets WHERE review_item_id = ? "
                + "AND package_id = ? AND submitted_at IS NULL", Integer.class, reviewId, replacement.packageId()));
    }

    @Test
    void getReviewSkipsWhenAnOpenSetPackageIsRemovedAndNoReplacementRemains() {
        UUID user = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        PackageVersion removed = practiceSet(kpA, kpA, kpA);
        topics.execute(user);
        insertBlockingReviewWithFailedSets(user, reviewId, 0);

        var first = getReview.execute(user, reviewId);
        assertEquals(removed.packageId(), first.set().packageId());
        versions.remove(removed.packageVersionId());
        when(content.getPackageVersion(removed.packageVersionId())).thenThrow(
                new LearningRequestException(404, "NOT_FOUND", "Package version was not found"));

        var reopened = getReview.execute(user, reviewId);

        assertEquals("SKIPPED", reopened.reviewStatus());
        assertNull(reopened.set());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM review_sets WHERE review_item_id = ? "
                + "AND submitted_at IS NULL", Integer.class, reviewId));
    }

    @Test
    void getReviewAndTheoryCheckCompleteAnArchivedTheoryStep() {
        UUID user = UUID.randomUUID();
        UUID getReviewId = UUID.randomUUID();
        UUID theoryCheckReviewId = UUID.randomUUID();
        PackageVersion nextSet = practiceSet(kpA, kpA, kpA);
        topics.execute(user);
        // One pending review per point and learner, so the two paths use two points.
        insertTheoryReview(user, getReviewId, kpA);
        insertTheoryReview(user, theoryCheckReviewId, kpB);
        when(content.getLesson(lesson)).thenThrow(
                new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài học."));

        var opened = getReview.execute(user, getReviewId);
        var checked = theoryCheck.execute(user, theoryCheckReviewId,
                new SubmitExerciseCommand(UUID.randomUUID(), List.of()));

        assertEquals("PRACTICE", opened.stage());
        assertEquals(nextSet.packageId(), opened.set().packageId());
        assertEquals("PRACTICE", checked.stage());
        assertEquals(0, checked.total());
    }

    @Test
    void aSecondFailedSetDoesNotLoadLessonPracticeSetsAndDiagnosisWaitsForContent() {
        UUID user = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        PackageVersion secondSet = practiceSet(kpA, kpA, kpA);
        PackageVersion nextSet = practiceSet(kpA, kpA, kpA);
        PackageVersion probeSet = practiceSet(kpB, kpB, kpB);
        topics.execute(user);
        insertBlockingReviewWithFailedSets(user, reviewId, 1);
        var opened = getReview.execute(user, reviewId);
        assertEquals(secondSet.packageId(), opened.set().packageId());

        when(content.prerequisites(List.of(kpA))).thenThrow(
                new LearningRequestException(503, "CONTENT_UNAVAILABLE", "Content is unavailable"));
        clearInvocations(content);
        var failed = submitReview.execute(user, reviewId, new SubmitReviewCommand(opened.set().reviewSetId(),
                UUID.randomUUID(), answers(items(secondSet), "B", "B", "B").answers()));
        int reviewSetCount = jdbc.queryForObject("SELECT count(*) FROM review_sets WHERE review_item_id = ?",
                Integer.class, reviewId);
        assertEquals("PENDING", failed.reviewStatus());
        verify(content, org.mockito.Mockito.never()).lessonPracticeSets(any());

        var unavailable = assertThrows(LearningRequestException.class, () -> getReview.execute(user, reviewId));
        assertEquals(503, unavailable.getStatus());
        assertEquals(reviewSetCount, jdbc.queryForObject("SELECT count(*) FROM review_sets WHERE review_item_id = ?",
                Integer.class, reviewId));

        // doReturn: the throwing stub above would fire again if prerequisites were called inside when(...).
        org.mockito.Mockito.doReturn(Map.of(kpA, List.of(kpB))).when(content).prerequisites(List.of(kpA));
        when(content.searchPracticeSets(eq(kpB), anyList(), eq(3), eq(6))).thenReturn(List.of(
                new PracticeSet(probeSet.packageId(), probeSet.packageVersionId(), "PS", 3, 3)));
        var recovered = getReview.execute(user, reviewId);

        assertEquals(ReviewResult.DIAGNOSING, recovered.state());
        assertNull(recovered.set());
        assertEquals(reviewSetCount, jdbc.queryForObject("SELECT count(*) FROM review_sets WHERE review_item_id = ?",
                Integer.class, reviewId));
    }

    @Test
    void aClosedReviewSetReplayReturnsItsSavedResponseAfterItsPackageIsRemoved() {
        UUID user = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        PackageVersion set = practiceSet(kpA, kpA, kpA);
        topics.execute(user);
        insertBlockingReviewWithFailedSets(user, reviewId, 0);
        var opened = getReview.execute(user, reviewId);
        UUID requestId = UUID.randomUUID();
        SubmitReviewCommand command = new SubmitReviewCommand(opened.set().reviewSetId(), requestId,
                answers(items(set), "B", "B", "B").answers());

        var submitted = submitReview.execute(user, reviewId, command);
        when(content.getPackageVersion(set.packageVersionId())).thenThrow(
                new LearningRequestException(404, "NOT_FOUND", "Package version was not found"));

        assertEquals(submitted, submitReview.execute(user, reviewId, command));
        verify(content, times(2)).getPackageVersion(set.packageVersionId());
    }

    @Test
    void aChangedPackageAssignmentRetriesReviewPreparationOnceThenReturnsConflict() {
        UUID user = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        UUID competingReviewId = UUID.randomUUID();
        PackageVersion candidate = practiceSet(kpA, kpA, kpA);
        AtomicBoolean assigned = new AtomicBoolean();
        AtomicInteger searches = new AtomicInteger();
        topics.execute(user);
        insertBlockingReviewWithFailedSets(user, reviewId, 0);
        when(content.searchPracticeSets(eq(kpA), anyList(), eq(3), eq(1), eq(lesson))).thenAnswer(invocation -> {
            searches.incrementAndGet();
            if (assigned.compareAndSet(false, true)) {
                jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, "
                                + "trigger_kind) VALUES (?, ?, ?, ?, 'PENDING', 'READING', 'ASSESSMENT')",
                        competingReviewId, user, kpB, lesson);
                jdbc.update("INSERT INTO review_sets (id, review_item_id, user_id, package_id, package_version_id) "
                                + "VALUES (?, ?, ?, ?, ?)", UUID.randomUUID(), competingReviewId, user,
                        candidate.packageId(), candidate.packageVersionId());
            }
            return List.of(new PracticeSet(candidate.packageId(), candidate.packageVersionId(), "PS", 3, 3));
        });

        var conflict = assertThrows(LearningRequestException.class, () -> getReview.execute(user, reviewId));

        assertEquals(409, conflict.getStatus());
        assertEquals("REVIEW_SET_CLOSED", conflict.getCode());
        assertEquals(2, searches.get());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM review_sets WHERE review_item_id = ? "
                + "AND submitted_at IS NULL", Integer.class, reviewId));
    }

    @Test
    void aBlockingFailedSetDoesNotRefreshLessonPracticeSets() {
        UUID user = UUID.randomUUID();
        UUID reviewId = UUID.randomUUID();
        PackageVersion set = practiceSet(kpA, kpA, kpA);
        topics.execute(user);
        insertBlockingReviewWithFailedSets(user, reviewId, 1);
        UUID openSetId = UUID.randomUUID();
        jdbc.update("INSERT INTO review_sets (id, review_item_id, user_id, package_id, package_version_id) "
                        + "VALUES (?, ?, ?, ?, ?)", openSetId, reviewId, user, set.packageId(), set.packageVersionId());
        clearInvocations(content);

        var result = submitReview.execute(user, reviewId, new SubmitReviewCommand(openSetId, UUID.randomUUID(),
                answers(items(set), "B", "B", "B").answers()));

        assertEquals("PENDING", result.reviewStatus());
        verify(content, org.mockito.Mockito.never()).lessonPracticeSets(any());
    }

    private void insertTheoryReview(UUID user, UUID reviewId, UUID knowledgePoint) {
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, stage, "
                        + "theory_reason, skill, trigger_kind) VALUES (?, ?, ?, ?, 'PENDING', 'THEORY', "
                        + "'SECOND_FAIL', 'READING', 'PRACTICE')",
                reviewId, user, knowledgePoint, lesson);
    }

    @Test
    void newReviewsStartWithTheoryForLowScoresAndMistakesMadeInTheLesson() {
        UUID user = UUID.randomUUID();
        PackageVersion mixed = practiceSet(kpA, kpA, kpA, kpA, kpB, kpB);
        practiceSet(kpA, kpB);
        topics.execute(user);
        exercise.execute(user, lesson, block, answers(List.of(lessonQuestionA, lessonQuestionB), "B", "A"));
        exercise.execute(user, lesson, block, answers(List.of(lessonQuestionA, lessonQuestionB), "A", "A"));

        var attempt = start.execute(user, lesson, mixed.packageId());
        var submitted = practice.execute(user, attempt.attemptId(), answers(items(mixed), "A", "A", "B", "B", "B", "B"));
        Map<UUID, String> reasons = new HashMap<>();
        for (var created : submitted.reviewsCreated()) {
            assertEquals("THEORY", created.stage());
            reasons.put(created.knowledgePointId(), jdbc.queryForObject(
                    "SELECT theory_reason FROM review_items WHERE id = ?", String.class, created.reviewId()));
        }
        assertEquals(Map.of(kpA, "WRONG_IN_LESSON", kpB, "LOW_SCORE"), reasons);

        // A review from an assessment result is checked against the lesson when first opened.
        jdbc.update("UPDATE review_items SET status = 'DONE' WHERE user_id = ?", user);
        UUID assessmentReview = UUID.randomUUID();
        jdbc.update("INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind) "
                + "VALUES (?, ?, ?, ?, 'PENDING', 'READING', 'ASSESSMENT')", assessmentReview, user, kpA, lesson);
        var opened = getReview.execute(user, assessmentReview);
        assertEquals("THEORY", opened.stage());
        assertEquals("WRONG_IN_LESSON", opened.theoryReason());
        assertNull(opened.set());
    }

    private PackageVersion practiceSet(UUID... kps) {
        UUID packageId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        List<Item> items = new ArrayList<>();
        for (int index = 0; index < kps.length; index++) {
            items.add(new Item(UUID.randomUUID(), index + 1, "Choose", options(), Map.of("type", "CHOICE",
                    "correct", "A"), "Because A", "Look again", BigDecimal.ONE,
                    List.of(new KnowledgePointMapping(kps[index], BigDecimal.ONE))));
        }
        PackageVersion version = new PackageVersion(versionId, packageId, "PRACTICE_SET", null, Map.of(),
                List.of(new Section(UUID.randomUUID(), "Practice", "READING", null, 1, "Passage", items)));
        versions.put(versionId, version);
        return version;
    }

    private static Question lessonQuestion(UUID id, int sortOrder, UUID kp) {
        return new Question(id, sortOrder, "Choose", options(), Map.of("type", "CHOICE", "correct", "A"),
                "Because A", List.of(kp), null, "Lesson hint");
    }

    private static List<Option> options() {
        return List.of(new Option("A", "Correct", 1), new Option("B", "Wrong", 2));
    }

    private static List<UUID> items(PackageVersion version) {
        return version.sections().getFirst().items().stream().map(Item::questionVersionId).toList();
    }

    private static SubmitExerciseCommand answers(List<UUID> questions, String... values) {
        List<SubmitExerciseCommand.Answer> answers = new ArrayList<>();
        for (int index = 0; index < questions.size(); index++) {
            answers.add(new SubmitExerciseCommand.Answer(questions.get(index), values[index]));
        }
        return new SubmitExerciseCommand(UUID.randomUUID(), answers);
    }

    private int count(String from) {
        return jdbc.queryForObject("SELECT count(*) FROM " + from, Integer.class);
    }
}
