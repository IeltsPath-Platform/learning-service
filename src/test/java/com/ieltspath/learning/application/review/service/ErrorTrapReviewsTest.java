package com.ieltspath.learning.application.review.service;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verifyNoInteractions;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.mastery.aggregate.MasteryProfile;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.repository.MasteryProfileRepository;
import com.ieltspath.learning.domain.mastery.vo.ErrorTraps;
import com.ieltspath.learning.domain.mastery.vo.MasteryTier;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.service.ReviewRule.ReviewCandidate;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.ieltspath.learning.application.curriculum.service.CompletedLessonLocator;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;

class ErrorTrapReviewsTest {
    private final UUID user = UUID.randomUUID();
    private final UUID lesson = UUID.randomUUID();
    private final UUID parent = UUID.randomUUID();
    private final UUID trap = UUID.randomUUID();
    private final UUID assigned = UUID.randomUUID();
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final MasteryProfileRepository profiles = mock(MasteryProfileRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final CompletedLessonLocator lessonLocator = mock(CompletedLessonLocator.class);
    private final ErrorTrapCatalog catalog = mock(ErrorTrapCatalog.class);
    private ErrorTrapReviews subject;

    @BeforeEach
    void setUp() {
        subject = new ErrorTrapReviews(reviews, profiles, attempts, evidence, content, content, lessonLocator, catalog, 1);
        when(catalog.load()).thenReturn(new ErrorTraps(Map.of("TFNG_NG_AS_FALSE", trap), Map.of(trap, parent),
                Map.of(parent, List.of(trap))));
        when(profiles.findErrorTrapProfiles(user)).thenReturn(List.of(profile(trap, .2, MasteryTier.PRIORITY)));
        when(reviews.findPending(user)).thenReturn(List.of());
        when(attempts.revealedPackageIds(user)).thenReturn(java.util.Set.of());
        when(reviews.assignedPackageIds(user)).thenReturn(List.of(assigned));
        when(lessonLocator.teaching(user, parent)).thenReturn(Optional.of(lesson));
        when(content.searchPracticeSets(eq(parent), anyList(), eq(3), eq(1), eq(lesson), eq("TFNG_NG_AS_FALSE")))
                .thenReturn(List.of(new LearningContentClient.PracticeSet(UUID.randomUUID(), UUID.randomUUID(),
                        "TRAP_SET", 3, 3, null, null, 2)));
    }

    @Test
    void createsOptionalErrorPatternReviewForParentWhenTrapIsPriorityAndSetHasEnoughTrapQuestions() {
        subject.create(user, null, List.of(trap));

        verify(reviews).insertPending(user, List.of(new ReviewCandidate(parent, lesson, null)), false, "ERROR_PATTERN");
        verify(content).searchPracticeSets(eq(parent), anyList(), eq(3), eq(1), eq(lesson), eq("TFNG_NG_AS_FALSE"));
    }

    @Test
    void aReviewMadeFromAPracticeAttemptRemembersTheAttemptSoAReportCanFindIt() {
        UUID attempt = UUID.randomUUID();

        subject.create(user, null, List.of(trap), attempt);

        verify(reviews).insertPending(user, List.of(new ReviewCandidate(parent, lesson, null)), false, "ERROR_PATTERN",
                attempt);
        verify(reviews, org.mockito.Mockito.never()).insertPending(user, List.of(new ReviewCandidate(parent, lesson, null)),
                false, "ERROR_PATTERN");
    }

    @Test
    void skipsWhenParentAlreadyHasPendingReview() {
        when(reviews.findPending(user)).thenReturn(List.of(pending(parent)));
        subject.create(user, null, List.of(trap));
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test
    void skipsWhenNoSetHasAtLeastTwoTrapQuestions() {
        when(content.searchPracticeSets(eq(parent), anyList(), eq(3), eq(1), eq(lesson), eq("TFNG_NG_AS_FALSE")))
                .thenReturn(List.of(new LearningContentClient.PracticeSet(UUID.randomUUID(), UUID.randomUUID(),
                        "NO_TRAP_SET", 3, 3, null, null, 1)));
        subject.create(user, null, List.of(trap));
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test
    void ignoresContentFailureSoSubmissionCanComplete() {
        when(content.searchPracticeSets(eq(parent), anyList(), eq(3), eq(1), eq(lesson), eq("TFNG_NG_AS_FALSE")))
                .thenThrow(new IllegalStateException("content unavailable"));
        subject.create(user, null, List.of(trap));
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test
    void skipsNonPriorityChildrenAndParentsWithoutACompletedLesson() {
        when(profiles.findErrorTrapProfiles(user)).thenReturn(List.of(profile(trap, .4, MasteryTier.CONSOLIDATE)));
        subject.create(user, null, List.of(trap));
        verify(lessonLocator, never()).teaching(user, parent);
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());

        when(profiles.findErrorTrapProfiles(user)).thenReturn(List.of(profile(trap, .2, MasteryTier.PRIORITY)));
        when(lessonLocator.teaching(user, parent)).thenReturn(Optional.empty());
        subject.create(user, null, List.of(trap));
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test
    void usesTheSubmissionLessonWhenItTeachesTheParent() {
        LearningContentClient.Lesson source = new LearningContentClient.Lesson(lesson, UUID.randomUUID(), "L1", "Lesson",
                null, 1, List.of(parent), List.of());
        when(content.getLesson(lesson)).thenReturn(source);

        subject.create(user, lesson, List.of(trap));

        verify(lessonLocator, never()).teaching(user, parent);
        verify(reviews).insertPending(user, List.of(new ReviewCandidate(parent, lesson, null)), false, "ERROR_PATTERN");
    }

    @Test
    void honorsThePerSubmissionReviewLimitInWeakestFirstOrder() {
        UUID secondParent = UUID.randomUUID();
        UUID secondTrap = UUID.randomUUID();
        when(catalog.load()).thenReturn(new ErrorTraps(Map.of("A_ERROR", trap, "B_ERROR", secondTrap),
                Map.of(trap, parent, secondTrap, secondParent), Map.of(parent, List.of(trap),
                secondParent, List.of(secondTrap))));
        when(profiles.findErrorTrapProfiles(user)).thenReturn(List.of(
                profile(trap, .3, MasteryTier.PRIORITY), profile(secondTrap, .1, MasteryTier.PRIORITY)));
        when(lessonLocator.teaching(user, secondParent)).thenReturn(Optional.of(UUID.randomUUID()));
        when(content.searchPracticeSets(any(), anyList(), eq(3), eq(1), any(), any()))
                .thenReturn(List.of(new LearningContentClient.PracticeSet(UUID.randomUUID(), UUID.randomUUID(),
                        "TRAP_SET", 3, 3, null, null, 2)));

        subject.create(user, null, List.of(trap, secondTrap));

        verify(reviews, times(1)).insertPending(eq(user), anyList(), eq(false), eq("ERROR_PATTERN"));
        verify(content, times(1)).searchPracticeSets(eq(secondParent), anyList(), eq(3), eq(1),
                any(), eq("B_ERROR"));
    }

    /** An examiner marked the error once: the parent is reviewed at once, whatever the trap's mastery tier. */
    @Test
    void aMarkedErrorReviewsItsParentWithoutWaitingForThePriorityTier() {
        when(profiles.findErrorTrapProfiles(user)).thenReturn(List.of(profile(trap, .9, MasteryTier.MAINTAIN)));

        int created = subject.createForMarkedCodes(user, null,
                List.of(new ErrorTrapReviews.MarkedErrorTrap("TFNG_NG_AS_FALSE", trap, 1)), 2);

        assertEquals(1, created);
        verify(reviews).insertPending(user, List.of(new ReviewCandidate(parent, lesson, null)), false, "ERROR_PATTERN");
    }

    @Test
    void theMarkedErrorsShareTheLimitAndTheParentWithAPendingReviewIsSkipped() {
        UUID otherTrap = UUID.randomUUID(), otherParent = UUID.randomUUID();
        when(catalog.load()).thenReturn(new ErrorTraps(
                Map.of("TFNG_NG_AS_FALSE", trap, "B_ERROR", otherTrap),
                Map.of(trap, parent, otherTrap, otherParent),
                Map.of(parent, List.of(trap), otherParent, List.of(otherTrap))));
        when(lessonLocator.teaching(user, otherParent)).thenReturn(Optional.of(lesson));
        when(content.searchPracticeSets(eq(otherParent), anyList(), eq(3), eq(1), eq(lesson), eq("B_ERROR")))
                .thenReturn(List.of(new LearningContentClient.PracticeSet(UUID.randomUUID(), UUID.randomUUID(),
                        "B_SET", 3, 3, null, null, 2)));
        when(reviews.findPending(user)).thenReturn(List.of(pending(parent)));

        int created = subject.createForMarkedCodes(user, null, List.of(
                new ErrorTrapReviews.MarkedErrorTrap("TFNG_NG_AS_FALSE", trap, 2),
                new ErrorTrapReviews.MarkedErrorTrap("B_ERROR", otherTrap, 1)), 1);

        assertEquals(1, created, "the first marked error's parent has a pending review, so the second one takes the single slot");
        verify(reviews).insertPending(user, List.of(new ReviewCandidate(otherParent, lesson, null)), false, "ERROR_PATTERN");
        verify(reviews, times(1)).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test
    void anErrorWithoutATrapPointOrWithoutAMatchingSetCreatesNothing() {
        assertEquals(0, subject.createForMarkedCodes(user, null,
                List.of(new ErrorTrapReviews.MarkedErrorTrap("UNKNOWN", UUID.randomUUID(), 1)), 2));

        when(content.searchPracticeSets(eq(parent), anyList(), eq(3), eq(1), eq(lesson), eq("TFNG_NG_AS_FALSE")))
                .thenReturn(List.of(new LearningContentClient.PracticeSet(UUID.randomUUID(), UUID.randomUUID(),
                        "NO_TRAP_SET", 3, 3, null, null, 1)));
        assertEquals(0, subject.createForMarkedCodes(user, null,
                List.of(new ErrorTrapReviews.MarkedErrorTrap("TFNG_NG_AS_FALSE", trap, 1)), 2));
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test
    void dueFindsThePriorityTrapWithoutAskingContent() {
        var due = subject.due(user, List.of(trap));

        assertEquals(List.of(new ErrorTrapReviews.DueTrap(trap, "TFNG_NG_AS_FALSE", parent)), due);
        verifyNoInteractions(content);
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test
    void dueSkipsAParentThatAlreadyWaitsAndANonPriorityTrap() {
        when(reviews.findPending(user)).thenReturn(List.of(pending(parent)));
        assertEquals(List.of(), subject.due(user, List.of(trap)));

        when(reviews.findPending(user)).thenReturn(List.of());
        when(profiles.findErrorTrapProfiles(user)).thenReturn(List.of(profile(trap, .4, MasteryTier.CONSOLIDATE)));
        assertEquals(List.of(), subject.due(user, List.of(trap)));
    }

    @Test
    void resolveAsksContentAndCreatePlannedStoresWithTheAttemptWithoutAskingAgain() {
        UUID attempt = UUID.randomUUID();
        var due = subject.due(user, List.of(trap));

        var planned = subject.resolve(user, null, due);
        clearInvocations(content);
        int created = subject.createPlanned(user, planned, attempt);

        assertEquals(List.of(new ErrorTrapReviews.PlannedTrap(trap, "TFNG_NG_AS_FALSE", parent, lesson, true)), planned);
        assertEquals(1, created);
        verifyNoInteractions(content);
        verify(reviews).insertPending(user, List.of(new ReviewCandidate(parent, lesson, null)), false, "ERROR_PATTERN",
                attempt);
    }

    @Test
    void createPlannedWithoutAnAttemptUsesTheFourArgumentInsertAndStopsAtTheLimit() {
        UUID secondParent = UUID.randomUUID();
        var planned = List.of(new ErrorTrapReviews.PlannedTrap(trap, "A", parent, lesson, true),
                new ErrorTrapReviews.PlannedTrap(UUID.randomUUID(), "B", secondParent, lesson, true));

        assertEquals(1, subject.createPlanned(user, planned, (UUID) null));

        verify(reviews, times(1)).insertPending(eq(user), anyList(), eq(false), eq("ERROR_PATTERN"));
    }

    private MasteryProfile profile(UUID kp, double mastery, MasteryTier tier) {
        return new MasteryProfile(user, kp, mastery, tier, 4, 0, Instant.EPOCH, null, null, List.of());
    }

    private PendingReview pending(UUID kp) {
        return new PendingReview(UUID.randomUUID(), lesson, kp, null, true, "PRACTICE");
    }

    @Test
    void planReadsTheSetsOfTheParentBeforeAnyLock() {
        var planned = subject.plan(user, lesson, List.of(new ErrorTrapReviews.MarkedErrorTrap("TFNG_NG_AS_FALSE", trap, 2)));

        assertEquals(List.of(new ErrorTrapReviews.PlannedTrap(trap, "TFNG_NG_AS_FALSE", parent, lesson, true)), planned);
        verify(content).searchPracticeSets(eq(parent), anyList(), eq(3), eq(1), eq(lesson), eq("TFNG_NG_AS_FALSE"));
    }

    @Test
    void aParentWithOnlyOneTrapQuestionIsPlannedWithoutSets() {
        when(content.searchPracticeSets(eq(parent), anyList(), eq(3), eq(1), eq(lesson), eq("TFNG_NG_AS_FALSE")))
                .thenReturn(List.of(new LearningContentClient.PracticeSet(UUID.randomUUID(), UUID.randomUUID(),
                        "ONE_TRAP", 3, 3, null, null, 1)));

        var planned = subject.plan(user, lesson, List.of(new ErrorTrapReviews.MarkedErrorTrap("TFNG_NG_AS_FALSE", trap, 1)));

        assertEquals(false, planned.get(0).hasTrapSets());
    }

    @Test
    void aMarkedTrapWithNoLessonIsPlannedWithoutSearching() {
        when(lessonLocator.teaching(user, parent)).thenReturn(Optional.empty());

        var planned = subject.plan(user, null, List.of(new ErrorTrapReviews.MarkedErrorTrap("TFNG_NG_AS_FALSE", trap, 1)));

        assertEquals(null, planned.get(0).lessonId());
        verify(content, never()).searchPracticeSets(any(), anyList(), anyInt(), anyInt(), any(), any());
    }

    @Test
    void createPlannedMakesNoContentCallAndCreatesTheOptionalReview() {
        var planned = List.of(new ErrorTrapReviews.PlannedTrap(trap, "TFNG_NG_AS_FALSE", parent, lesson, true));

        assertEquals(1, subject.createPlanned(user, planned, 1));

        verifyNoInteractions(content);
        verify(reviews).insertPending(eq(user), eq(List.of(new ReviewCandidate(parent, lesson, null))), eq(false), eq("ERROR_PATTERN"));
    }

    @Test
    void createPlannedSkipsAParentWithAPendingReviewAndHonoursTheLimit() {
        when(reviews.findPending(user)).thenReturn(List.of(new PendingReview(UUID.randomUUID(), lesson, parent, null, false,
                "ERROR_PATTERN")));
        var planned = List.of(new ErrorTrapReviews.PlannedTrap(trap, "TFNG_NG_AS_FALSE", parent, lesson, true));

        assertEquals(0, subject.createPlanned(user, planned, 1));
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }

    @Test
    void createPlannedWritesNothingWithoutTrapSetsOrALesson() {
        var planned = List.of(
                new ErrorTrapReviews.PlannedTrap(trap, "TFNG_NG_AS_FALSE", parent, lesson, false),
                new ErrorTrapReviews.PlannedTrap(trap, "TFNG_NG_AS_FALSE", parent, null, true));

        assertEquals(0, subject.createPlanned(user, planned, 2));
        verify(reviews, never()).insertPending(any(), anyList(), anyBoolean(), anyString());
    }
}
