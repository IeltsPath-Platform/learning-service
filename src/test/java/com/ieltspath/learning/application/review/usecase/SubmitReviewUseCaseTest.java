package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.gamification.service.GamificationRecorder;
import com.ieltspath.learning.application.mastery.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.command.SubmitReviewCommand;
import com.ieltspath.learning.application.review.port.ReviewSubmissionLog;
import com.ieltspath.learning.application.review.result.ReviewSubmissionResult;
import com.ieltspath.learning.application.review.service.ErrorTrapReviews;
import com.ieltspath.learning.application.review.service.ReviewSettings;
import com.ieltspath.learning.application.review.service.TrapReviewCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.gamification.vo.GamificationSummary;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SubmitReviewUseCaseTest {
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final LearnerLock lock = mock(LearnerLock.class);
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final ReviewSubmissionLog submissions = mock(ReviewSubmissionLog.class);
    private final PracticeProgress practice = mock(PracticeProgress.class);
    private final QuestionEvents questionEvents = mock(QuestionEvents.class);
    private final MasteryProfileUpdater masteryProfiles = mock(MasteryProfileUpdater.class);
    private final GamificationRecorder recorder = mock(GamificationRecorder.class);
    private final ErrorTrapEvidence errorTrapEvidence = mock(ErrorTrapEvidence.class);
    private final TrapReviewCompletion trapReviews = mock(TrapReviewCompletion.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final List<String> events = new ArrayList<>();
    private boolean transactionOpen;

    private final UUID user = UUID.randomUUID();
    private final UUID reviewId = UUID.randomUUID();
    private final UUID lessonId = UUID.randomUUID();
    private final UUID setId = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID questionId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final SubmitReviewCommand command = new SubmitReviewCommand(setId, requestId,
            List.of(new SubmitExerciseCommand.Answer(questionId, "A")));
    private final GamificationSummary summary = new GamificationSummary(10, false, 10, 1, false);
    private final KnowledgePointCatalogRepository catalog = mock(KnowledgePointCatalogRepository.class);
    private final SubmitReviewUseCase useCase = new SubmitReviewUseCase(content, lock, evidence, reviews, attempts,
            submissions, practice, questionEvents, masteryProfiles, recorder, errorTrapEvidence,
            ReviewSettings.defaults(), trapReviews, manager, new WritingObjectiveFilter(catalog),
            mock(SubmitWritingReviewUseCase.class));

    SubmitReviewUseCaseTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> {
            transactionOpen = true;
            events.add("open");
            return new SimpleTransactionStatus();
        });
        doAnswer(call -> {
            transactionOpen = false;
            events.add("commit");
            return null;
        }).when(manager).commit(any());
        doAnswer(call -> {
            transactionOpen = false;
            events.add("rollback");
            return null;
        }).when(manager).rollback(any());
        when(submissions.find(requestId)).thenReturn(Optional.empty());
        when(reviews.findOwned(user, reviewId)).thenAnswer(call -> Optional.of(review(setId)));
        when(content.getPackageVersion(versionId)).thenReturn(version());
        when(recorder.recordCorrectAnswers(eq(user), eq(requestId), anyList(), anySupplier())).thenAnswer(call -> {
            call.<Supplier<Map<UUID, String>>>getArgument(3).get();
            return summary;
        });
        doAnswer(call -> {
            events.add(transactionOpen ? "difficulties read inside the transaction" : "difficulties read outside");
            return Map.of(questionId, "EASY");
        }).when(recorder).difficultiesOf(anyList());
        doAnswer(call -> {
            events.add(transactionOpen ? "trap reviews inside the transaction" : "trap reviews outside");
            return null;
        }).when(trapReviews).run(any(), any(), any(), any());
    }

    @Test
    void difficultiesAreReadWithNoTransactionOpenAndTrapReviewsAreCreatedAfterCommit() {
        var due = List.of(new ErrorTrapReviews.DueTrap(UUID.randomUUID(), "CODE", UUID.randomUUID()));
        when(errorTrapEvidence.dueReviews(eq(user), anyList())).thenReturn(due);

        ReviewSubmissionResult result = useCase.execute(user, reviewId, command);

        assertTrue(result.setPassed());
        assertEquals(List.of("open", "rollback", "difficulties read outside", "open", "commit",
                "trap reviews outside"), events);
        verify(trapReviews).run(user, lessonId, due, null);
        verify(submissions).save(eq(setId), any());
    }

    @Test
    void aRequestAnsweredWhileThisOneWaitedIsReplayedWithoutAnyRemoteRead() {
        var stored = new ReviewSubmissionResult("DONE", true, List.of(), null);
        when(submissions.find(requestId)).thenReturn(Optional.empty(),
                Optional.of(new ReviewSubmissionLog.Stored(user, reviewId, setId, stored)));

        ReviewSubmissionResult result = useCase.execute(user, reviewId, command);

        assertSame(stored, result);
        verify(recorder, never()).difficultiesOf(anyList());
        verifyNoInteractions(questionEvents, masteryProfiles);
        verify(trapReviews).run(user, null, List.of(), null);
        assertEquals(List.of("open", "commit", "trap reviews outside"), events);
    }

    @Test
    void aSetClosedInsideTheTransactionRefusesBeforeDifficultiesAreAsked() {
        when(reviews.findOwned(user, reviewId)).thenReturn(Optional.of(review(setId)),
                Optional.of(review(UUID.randomUUID())));

        var refused = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command));

        assertEquals("REVIEW_SET_CLOSED", refused.getCode());
        verify(recorder, never()).difficultiesOf(anyList());
        verifyNoInteractions(trapReviews, questionEvents);
        assertEquals(List.of("open", "rollback"), events);
    }

    @Test
    void aFailingDifficultiesReadFailsTheSubmissionAndStoresNothing() {
        var unavailable = new LearningRequestException(503, "CONTENT_UNAVAILABLE", "Dịch vụ nội dung tạm thời không khả dụng.");
        doAnswer(call -> {
            events.add(transactionOpen ? "difficulties read inside the transaction" : "difficulties read outside");
            throw unavailable;
        }).when(recorder).difficultiesOf(anyList());

        var failed = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command));

        assertSame(unavailable, failed);
        assertEquals(List.of("open", "rollback", "difficulties read outside"), events);
        verify(submissions, never()).save(any(), any());
        verifyNoInteractions(trapReviews);
    }

    @Test
    void aReviewAtTheTheoryStageIsRefusedBeforeContentIsAsked() {
        when(reviews.findOwned(user, reviewId)).thenAnswer(call -> Optional.of(ReviewItem.restore(reviewId, user,
                UUID.randomUUID(), lessonId, ReviewStatus.PENDING, null, 1, null, ReviewStage.THEORY, null, 0,
                "PRACTICE", true)));

        var refused = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command));

        assertEquals("THEORY_REQUIRED", refused.getCode());
        verifyNoInteractions(content, trapReviews);
        verify(manager, never()).getTransaction(any());
    }

    @Test
    void aFailingPackageReadFailsBeforeAnyTransactionOpens() {
        var unavailable = new LearningRequestException(503, "CONTENT_UNAVAILABLE", "Dịch vụ nội dung tạm thời không khả dụng.");
        when(content.getPackageVersion(versionId)).thenThrow(unavailable);

        var failed = assertThrows(LearningRequestException.class, () -> useCase.execute(user, reviewId, command));

        assertSame(unavailable, failed);
        verify(manager, never()).getTransaction(any());
        verifyNoInteractions(trapReviews, lock);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aWritingPointAnsweredInAReviewSetWritesEvidenceAndLogsTheAnswer(boolean correct) {
        UUID writingKp = UUID.randomUUID();
        when(content.getPackageVersion(versionId)).thenReturn(versionOn(writingKp));
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(writingKp, UUID.randomUUID(), true, LearningSkill.WRITING)));

        var answers = new SubmitReviewCommand(setId, UUID.randomUUID(), List.of(
                new SubmitExerciseCommand.Answer(questionId, correct ? "A" : "B")));
        ReviewSubmissionResult result = useCase.execute(user, reviewId, answers);

        assertEquals(correct, result.setPassed());
        verify(evidence).append(eq(user), argThat(rows -> rows.size() == 1
                && writingKp.equals(rows.getFirst().knowledgePointId()) && rows.getFirst().correct() == correct));
        verify(masteryProfiles).recordEvidence(eq(user), argThat(rows -> rows.size() == 1), anySet());
        verify(questionEvents, atLeastOnce()).record(argThat(logged -> logged.size() == 1));
    }

    @Test
    void aReadingPointAnsweredInAReviewSetStillWritesEvidence() {
        UUID readingKp = UUID.randomUUID();
        when(content.getPackageVersion(versionId)).thenReturn(versionOn(readingKp));
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(readingKp, UUID.randomUUID(), true, LearningSkill.READING)));

        useCase.execute(user, reviewId, command);

        verify(evidence, atLeastOnce()).append(eq(user), argThat(rows -> rows.size() == 1
                && readingKp.equals(rows.getFirst().knowledgePointId())));
    }

    private PackageVersion versionOn(UUID knowledgePoint) {
        Item item = new Item(questionId, 1, "Pick one", List.of(), Map.of("type", "CHOICE", "correct", "A"), null, null,
                BigDecimal.ONE, List.of(new LearningContentClient.KnowledgePointMapping(knowledgePoint, BigDecimal.ONE)));
        Section section = new Section(UUID.randomUUID(), "Section", null, null, 1, null, List.of(item));
        return new PackageVersion(versionId, packageId, "PRACTICE", UUID.randomUUID(), Map.of(), List.of(section), null);
    }

    private ReviewItem review(UUID openSetId) {
        return ReviewItem.restore(reviewId, user, UUID.randomUUID(), lessonId, ReviewStatus.PENDING,
                new ReviewSet(openSetId, packageId, versionId), 0, null, ReviewStage.PRACTICE, null, 0, "PRACTICE", true);
    }

    private PackageVersion version() {
        Item item = new Item(questionId, 1, "Pick one", List.of(), Map.of("type", "CHOICE", "correct", "A"), null, null,
                BigDecimal.ONE, List.of());
        Section section = new Section(UUID.randomUUID(), "Section", null, null, 1, null, List.of(item));
        return new PackageVersion(versionId, packageId, "PRACTICE", UUID.randomUUID(), Map.of(), List.of(section), null);
    }

    private static Supplier<Map<UUID, String>> anySupplier() {
        return any();
    }
}
