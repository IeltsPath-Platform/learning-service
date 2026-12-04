package com.ieltspath.learning.application.usecase;

import com.ieltspath.learning.application.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.command.SubmitReviewCommand;
import com.ieltspath.learning.application.exception.LearningRequestException;
import com.ieltspath.learning.application.port.LearnerLock;
import com.ieltspath.learning.application.port.LearningContentClient;
import com.ieltspath.learning.application.port.LearningContentClient.Item;
import com.ieltspath.learning.application.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.port.LearningContentClient.Section;
import com.ieltspath.learning.application.port.ReviewSubmissionLog;
import com.ieltspath.learning.application.result.ReviewSubmissionResult;
import com.ieltspath.learning.application.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.service.ErrorTrapReviews;
import com.ieltspath.learning.application.service.GamificationRecorder;
import com.ieltspath.learning.application.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.service.PracticeProgress;
import com.ieltspath.learning.application.service.QuestionEvents;
import com.ieltspath.learning.application.service.ReviewSettings;
import com.ieltspath.learning.application.service.TrapReviewCompletion;
import com.ieltspath.learning.domain.aggregate.ReviewItem;
import com.ieltspath.learning.domain.entity.ReviewSet;
import com.ieltspath.learning.domain.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.vo.GamificationSummary;
import com.ieltspath.learning.domain.vo.ReviewStage;
import com.ieltspath.learning.domain.vo.ReviewStatus;
import org.junit.jupiter.api.Test;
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
import static org.mockito.ArgumentMatchers.eq;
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
    private final SubmitReviewUseCase useCase = new SubmitReviewUseCase(content, lock, evidence, reviews, attempts,
            submissions, practice, questionEvents, masteryProfiles, recorder, errorTrapEvidence,
            ReviewSettings.defaults(), trapReviews, manager);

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
