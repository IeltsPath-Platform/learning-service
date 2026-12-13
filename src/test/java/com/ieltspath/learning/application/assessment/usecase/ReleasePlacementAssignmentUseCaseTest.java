package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.assessment.port.PlacementAttempts;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.domain.assessment.aggregate.PlacementAssignment;
import com.ieltspath.learning.domain.assessment.repository.PlacementAssignmentRepository;
import com.ieltspath.learning.domain.assessment.vo.PlacementPool;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ReleasePlacementAssignmentUseCaseTest {
    private final UUID user = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private final PlacementAssignmentRepository assignments = mock(PlacementAssignmentRepository.class);
    private final LearnerLock lock = mock(LearnerLock.class);
    private final PlacementAttempts attempts = mock(PlacementAttempts.class);
    private final TransactionTemplate transaction = new TransactionTemplate() {
        @Override public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(new SimpleTransactionStatus());
        }
    };

    private ReleasePlacementAssignmentUseCase release() {
        return new ReleasePlacementAssignmentUseCase(assignments, lock, attempts, transaction, ClockFixed.at(now));
    }

    @Test
    void anAssignmentWhoseAttemptWasSubmittedIsKept() {
        var assignment = assignment(UUID.randomUUID());
        when(assignments.findOwnedOpen(user, id)).thenReturn(Optional.of(assignment));
        when(attempts.latest()).thenReturn(Optional.of(new PlacementAttempts.Attempt(assignment.packageVersionId(),
                "SUBMITTED", now.minusSeconds(5))));

        assertThatThrownBy(() -> release().execute(user, id)).isInstanceOfSatisfying(LearningRequestException.class,
                error -> {
                    assertThat(error.getStatus()).isEqualTo(409);
                    assertThat(error.getCode()).isEqualTo("PLACEMENT_ALREADY_SUBMITTED");
                });
        assertThat(assignment.isReleased()).isFalse();
        verify(assignments, never()).save(any());
    }

    @Test
    void anUnsubmittedAttemptOrOneOfAnEarlierOrOtherAssignmentDoesNotKeepIt() {
        UUID version = UUID.randomUUID();
        for (var attempt : java.util.List.of(
                new PlacementAttempts.Attempt(version, "IN_PROGRESS", null),
                new PlacementAttempts.Attempt(version, "SUBMITTED", now.minusSeconds(600)),
                new PlacementAttempts.Attempt(UUID.randomUUID(), "SUBMITTED", now.minusSeconds(5)))) {
            var assignment = assignment(version);
            when(assignments.findOwnedOpen(user, id)).thenReturn(Optional.of(assignment));
            when(attempts.latest()).thenReturn(Optional.of(attempt));

            release().execute(user, id);

            assertThat(assignment.isReleased()).isTrue();
        }
    }

    private PlacementAssignment assignment(UUID version) {
        return PlacementAssignment.assign(id, user, UUID.randomUUID(), version, PlacementPool.BAND_3_5,
                now.minusSeconds(20));
    }

    @Test
    void releasesOnlyTheCallersOpenAssignment() {
        var assignment = PlacementAssignment.assign(id, user, UUID.randomUUID(), UUID.randomUUID(),
                PlacementPool.BAND_3_5, now.minusSeconds(20));
        when(assignments.findOwnedOpen(user, id)).thenReturn(Optional.of(assignment));
        release().execute(user, id);

        assertThat(assignment.isReleased()).isTrue();
        assertThat(assignment.releasedAt()).isEqualTo(now);
        verify(assignments).save(assignment);
    }

    @Test
    void anotherLearnersOrCompletedAssignmentCannotBeReleased() {
        when(assignments.findOwnedOpen(user, id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> release().execute(user, id)).isInstanceOfSatisfying(LearningRequestException.class,
                error -> assertThat(error.getStatus()).isEqualTo(404));
        verify(assignments, never()).save(any());
    }

    private static final class ClockFixed {
        static java.time.Clock at(Instant instant) {
            return java.time.Clock.fixed(instant, java.time.ZoneOffset.UTC);
        }
    }
}
