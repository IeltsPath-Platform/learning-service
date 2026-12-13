package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.assessment.service.PlacementCatalog;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.assessment.aggregate.LearnerPlacement;
import com.ieltspath.learning.domain.assessment.aggregate.PlacementAssignment;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.assessment.repository.PlacementAssignmentRepository;
import com.ieltspath.learning.domain.assessment.vo.PlacementPool;
import com.ieltspath.learning.domain.shared.vo.BandLevel;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class GetPlacementTestOptionsUseCaseTest {
    private final UUID user = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-01-01T12:00:00Z");
    private final PlacementAssignmentRepository assignments = mock(PlacementAssignmentRepository.class);
    private final LearnerPlacementRepository placements = mock(LearnerPlacementRepository.class);
    private final LearningContentClient content = mock(LearningContentClient.class);

    @Test
    void returnsPoolCountsPlacementAndOpenAssignment() {
        var open = PlacementAssignment.assign(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                PlacementPool.BAND_3_5, now.minusSeconds(60));
        when(assignments.countSince(eq(user), any())).thenReturn(1);
        when(assignments.oldestSince(eq(user), any())).thenReturn(Optional.empty());
        when(assignments.findOpen(user)).thenReturn(Optional.of(open));
        when(placements.find(user)).thenReturn(Optional.of(LearnerPlacement.create(user,
                new BandLevel(new BigDecimal("5.5")), UUID.randomUUID(), null, now.minusSeconds(300))));
        when(content.getPlacementPackages()).thenReturn(List.of(new LearningContentClient.PlacementPackage(
                UUID.randomUUID(), UUID.randomUUID(), "test", PlacementPool.BAND_3_5)));
        var catalog = new PlacementCatalog(content, Clock.fixed(now, ZoneOffset.UTC), 30);

        var result = new GetPlacementTestOptionsUseCase(assignments, placements, catalog,
                Clock.fixed(now, ZoneOffset.UTC), 3, 15).execute(user);

        assertThat(result.pools()).containsExactly(
                new com.ieltspath.learning.application.assessment.result.PlacementTestOptionsResult.PoolOption(PlacementPool.BAND_0_3, 0),
                new com.ieltspath.learning.application.assessment.result.PlacementTestOptionsResult.PoolOption(PlacementPool.BAND_3_5, 1),
                new com.ieltspath.learning.application.assessment.result.PlacementTestOptionsResult.PoolOption(PlacementPool.BAND_5_9, 0));
        assertThat(result.limitPer24h()).isEqualTo(3);
        assertThat(result.retakesLeft()).isEqualTo(2);
        assertThat(result.hasPlacement()).isTrue();
        assertThat(result.currentBand()).isEqualTo(5.5);
        assertThat(result.openAssignment().assignmentId()).isEqualTo(open.id());
    }

    @Test
    void aTestStartedBeforeTheReuseWindowIsNotOfferedAgain() {
        var stale = PlacementAssignment.assign(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(),
                PlacementPool.BAND_3_5, now.minusSeconds(16 * 60));
        when(assignments.countSince(eq(user), any())).thenReturn(1);
        when(assignments.oldestSince(eq(user), any())).thenReturn(Optional.empty());
        when(assignments.findOpen(user)).thenReturn(Optional.of(stale));
        when(placements.find(user)).thenReturn(Optional.empty());
        when(content.getPlacementPackages()).thenReturn(List.of());
        var catalog = new PlacementCatalog(content, Clock.fixed(now, ZoneOffset.UTC), 30);

        var result = new GetPlacementTestOptionsUseCase(assignments, placements, catalog,
                Clock.fixed(now, ZoneOffset.UTC), 3, 15).execute(user);

        assertThat(result.openAssignment()).isNull();
    }
}
