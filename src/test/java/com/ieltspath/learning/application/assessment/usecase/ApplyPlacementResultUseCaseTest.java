package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.assessment.command.AssessmentResult;
import com.ieltspath.learning.application.assessment.port.AssessmentResultLog;
import com.ieltspath.learning.application.review.service.ReviewReevaluation;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.domain.assessment.aggregate.LearnerPlacement;
import com.ieltspath.learning.domain.shared.vo.BandLevel;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import com.ieltspath.learning.domain.assessment.repository.CourseTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.assessment.repository.PlacementAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.PracticeTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.TopicTestAssignmentRepository;
import com.ieltspath.learning.domain.curriculum.repository.CourseProgressRepository;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;

class ApplyPlacementResultUseCaseTest {
    private final LearnerLock lock = mock(LearnerLock.class);
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final LearnerCurriculumRepository curricula = mock(LearnerCurriculumRepository.class);
    private final AssessmentResultLog results = mock(AssessmentResultLog.class);
    private final TopicTestAssignmentRepository assignments = mock(TopicTestAssignmentRepository.class);
    private final ReviewReevaluation reviews = mock(ReviewReevaluation.class);
    private final LearnerPlacementRepository placements = mock(LearnerPlacementRepository.class);
    private final CourseProgressRepository courseProgress = mock(CourseProgressRepository.class);
    private final CourseTestAssignmentRepository courseAssignments = mock(CourseTestAssignmentRepository.class);
    private final PlacementAssignmentRepository placementAssignments = mock(PlacementAssignmentRepository.class);
    private final com.ieltspath.learning.application.mastery.service.QuestionEvents questionEvents =
            mock(com.ieltspath.learning.application.mastery.service.QuestionEvents.class);
    private final com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater masteryProfiles =
            mock(com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater.class);
    private final ApplyAssessmentResultUseCase useCase = new ApplyAssessmentResultUseCase(
            lock, evidence, curricula, results, assignments, reviews, placements, courseProgress, courseAssignments,
            mock(com.ieltspath.learning.domain.assessment.repository.PracticeTestAssignmentRepository.class),
            new com.ieltspath.learning.application.assessment.service.PlacementAssignmentCompleter(placementAssignments),
            questionEvents, masteryProfiles,
            mock(com.ieltspath.learning.application.assessment.service.CourseOutcomeService.class),
            mock(com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.class),
            com.ieltspath.learning.application.writing.service.InMemoryCountedPrompts.counting(),
            new com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter(
                    mock(com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository.class)),
            mock(com.ieltspath.learning.application.mockexam.usecase.RefundMockExamFeeUseCase.class));
    private final UUID user = UUID.randomUUID();
    private final Instant completed = Instant.parse("2026-10-06T10:00:00Z");

    @Test
    void storesPlacementAfterLockAndVersionWithoutLearningEvidenceOrGates() {
        AssessmentResult event = event(UUID.randomUUID(), 1, "6.0", completed);
        useCase.execute(event);
        var order = inOrder(lock, results, placements);
        order.verify(lock).lock(user);
        order.verify(results).appliedVersion(user, event.attemptId());
        order.verify(results).recordVersion(user, event.attemptId(), 1, event.resultId());
        order.verify(placements).find(user);
        order.verify(placements).save(any());
        var saved = org.mockito.ArgumentCaptor.forClass(LearnerPlacement.class);
        verify(placements).save(saved.capture());
        assertThat(saved.getValue().band().value()).isEqualTo(new BigDecimal("6.0"));
        verifyNoInteractions(evidence, curricula, assignments, reviews, courseProgress, courseAssignments);
    }

    @Test
    void oldAttemptDoesNotSaveAndCurrentAttemptRegradeSavesNewBand() {
        UUID current = UUID.randomUUID();
        LearnerPlacement placement = LearnerPlacement.create(user, new BandLevel(new BigDecimal("6.5")),
                current, null, completed);
        when(placements.find(user)).thenReturn(Optional.of(placement));
        useCase.execute(event(UUID.randomUUID(), 1, "4.0", completed.minusSeconds(1)));
        verify(placements, never()).save(any());
        when(results.appliedVersion(user, current)).thenReturn(Optional.of(1));
        useCase.execute(event(current, 2, "7.0", completed));
        assertThat(placement.band().value()).isEqualTo(new BigDecimal("7.0"));
        verify(placements).save(placement);
        verify(evidence, never()).append(any(), any());
        verifyNoInteractions(curricula, assignments, reviews, courseProgress, courseAssignments);
    }

    @Test
    void missingBandAndAppliedVersionDoNotTouchPlacementState() {
        useCase.execute(event(UUID.randomUUID(), 1, null, completed));
        AssessmentResult replay = event(UUID.randomUUID(), 2, "6.0", completed);
        when(results.appliedVersion(user, replay.attemptId())).thenReturn(Optional.of(2));
        useCase.execute(replay);
        verifyNoInteractions(placements, evidence, curricula, assignments, reviews, courseProgress, courseAssignments);
        verify(results, never()).recordVersion(user, replay.attemptId(), 2, replay.resultId());
    }

    @Test
    void placementCompletionMarksTheMatchingAssignmentAndSavesItsAttemptId() {
        UUID attemptId = UUID.randomUUID();
        UUID packageVersionId = UUID.randomUUID();
        var assignment = com.ieltspath.learning.domain.assessment.aggregate.PlacementAssignment.assign(UUID.randomUUID(), user,
                UUID.randomUUID(), packageVersionId, com.ieltspath.learning.domain.assessment.vo.PlacementPool.BAND_3_5,
                completed.minusSeconds(30));
        when(placementAssignments.findOpenForResult(user, packageVersionId, completed))
                .thenReturn(Optional.of(assignment));

        useCase.execute(event(attemptId, 1, "6.0", completed, packageVersionId));

        verify(placementAssignments).save(assignment);
        assertThat(assignment.attemptId()).isEqualTo(attemptId);
        assertThat(assignment.completedAt()).isEqualTo(completed);
    }

    @Test
    void theBandIsWrittenBeforeTheAssignmentIsMatched() {
        UUID packageVersionId = UUID.randomUUID();
        when(placementAssignments.findOpenForResult(user, packageVersionId, completed)).thenReturn(Optional.empty());

        useCase.execute(event(UUID.randomUUID(), 1, "6.0", completed, packageVersionId));

        var order = inOrder(placements, placementAssignments);
        order.verify(placements).save(any(LearnerPlacement.class));
        order.verify(placementAssignments).findOpenForResult(user, packageVersionId, completed);
    }

    @Test
    void failingToMatchAssignmentDoesNotUndoThePlacementBand() {
        UUID packageVersionId = UUID.randomUUID();
        when(placementAssignments.findOpenForResult(user, packageVersionId, completed))
                .thenThrow(new IllegalStateException("database unavailable"));

        useCase.execute(event(UUID.randomUUID(), 1, "6.0", completed, packageVersionId));

        verify(placements).save(any(LearnerPlacement.class));
    }

    private AssessmentResult event(UUID attempt, int version, String band, Instant completedAt) {
        return event(attempt, version, band, completedAt, null);
    }

    private AssessmentResult event(UUID attempt, int version, String band, Instant completedAt, UUID packageVersionId) {
        return new AssessmentResult(UUID.randomUUID(), user, packageVersionId, attempt, UUID.randomUUID(), version,
                "PLACEMENT", completedAt, List.of(), band == null ? null : new BigDecimal(band));
    }

    @Test
    void aResultWaitingForAnExaminerWritesNoBandButStillFinishesItsAssignment() {
        UUID packageVersionId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        var assignment = com.ieltspath.learning.domain.assessment.aggregate.PlacementAssignment.assign(UUID.randomUUID(),
                user, UUID.randomUUID(), packageVersionId,
                com.ieltspath.learning.domain.assessment.vo.PlacementPool.BAND_3_5, completed.minusSeconds(30));
        when(placementAssignments.findOpenForResult(user, packageVersionId, completed))
                .thenReturn(Optional.of(assignment));

        useCase.execute(new AssessmentResult(UUID.randomUUID(), user, packageVersionId, attemptId, UUID.randomUUID(), 1,
                "PLACEMENT", completed, List.of(), new BigDecimal("4.0"), true));

        verifyNoInteractions(placements);
        assertThat(assignment.attemptId()).isEqualTo(attemptId);

        when(results.appliedVersion(user, attemptId)).thenReturn(Optional.of(1));
        useCase.execute(event(attemptId, 2, "4.5", completed, packageVersionId));

        verify(placements).save(any(LearnerPlacement.class));
    }

    @Test
    void anOlderAttemptGradedLaterKeepsTheBandOfTheNewerOne() {
        LearnerPlacement newer = LearnerPlacement.create(user, new BandLevel(new BigDecimal("6.5")),
                UUID.randomUUID(), completed, completed.plusSeconds(60));
        when(placements.find(user)).thenReturn(Optional.of(newer));

        useCase.execute(new AssessmentResult(UUID.randomUUID(), user, null, UUID.randomUUID(), UUID.randomUUID(), 2,
                "PLACEMENT", completed.plusSeconds(3600), List.of(), new BigDecimal("4.0"), false,
                completed.minusSeconds(3600)));

        verify(placements, never()).save(any());
        assertThat(newer.band().value()).isEqualTo(new BigDecimal("6.5"));
    }

    @Test
    void aLateResultMatchesOnlyAnAssignmentMadeBeforeItsAttemptWasHandedIn() {
        UUID packageVersionId = UUID.randomUUID();
        Instant submitted = completed.minusSeconds(3600);

        useCase.execute(new AssessmentResult(UUID.randomUUID(), user, packageVersionId, UUID.randomUUID(),
                UUID.randomUUID(), 1, "PLACEMENT", completed, List.of(), new BigDecimal("4.0"), false, submitted));

        verify(placementAssignments).findOpenForResult(user, packageVersionId, submitted);
    }

    @Test
    void aLaterVersionOfAMatchedAttemptTouchesNoOtherAssignment() {
        UUID packageVersionId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        var done = com.ieltspath.learning.domain.assessment.aggregate.PlacementAssignment.assign(UUID.randomUUID(), user,
                UUID.randomUUID(), packageVersionId,
                com.ieltspath.learning.domain.assessment.vo.PlacementPool.BAND_3_5, completed.minusSeconds(30));
        done.complete(attemptId, completed);
        when(placementAssignments.findByUser(user)).thenReturn(List.of(done));

        useCase.execute(event(attemptId, 2, "4.5", completed, packageVersionId));

        verify(placementAssignments, never()).findOpenForResult(any(), any(), any());
        verify(placementAssignments, never()).save(any());
    }
}
