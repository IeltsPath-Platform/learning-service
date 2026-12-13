package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.assessment.result.PlacementAssignmentResult;
import com.ieltspath.learning.application.assessment.result.PlacementTestOptionsResult;
import com.ieltspath.learning.application.assessment.service.PlacementCatalog;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.assessment.repository.PlacementAssignmentRepository;
import com.ieltspath.learning.domain.assessment.vo.PlacementPool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

@Service
public class GetPlacementTestOptionsUseCase {
    private final PlacementAssignmentRepository assignments;
    private final LearnerPlacementRepository placements;
    private final PlacementCatalog catalog;
    private final Clock clock;
    private final int limit;
    private final java.time.Duration reuseWindow;

    @Autowired
    public GetPlacementTestOptionsUseCase(PlacementAssignmentRepository assignments,
                                          LearnerPlacementRepository placements, PlacementCatalog catalog,
                                          @Value("${learning.placement.limit-per-24h:3}") int limit,
                                          @Value("${learning.placement.reuse-window-minutes:15}") long reuseMinutes) {
        this(assignments, placements, catalog, Clock.systemUTC(), limit, reuseMinutes);
    }
    GetPlacementTestOptionsUseCase(PlacementAssignmentRepository assignments, LearnerPlacementRepository placements,
                                   PlacementCatalog catalog, Clock clock, int limit, long reuseMinutes) {
        this.assignments = assignments; this.placements = placements; this.catalog = catalog; this.clock = clock;
        this.limit = limit; this.reuseWindow = java.time.Duration.ofMinutes(reuseMinutes);
    }

    public PlacementTestOptionsResult execute(UUID userId) {
        Instant now = clock.instant();
        Instant since = now.minus(java.time.Duration.ofHours(24));
        int used = assignments.countSince(userId, since);
        Instant next = used >= limit ? assignments.oldestSince(userId, since)
                .map(t -> t.plus(java.time.Duration.ofHours(24)))
                .orElse(null) : null;
        var current = placements.find(userId);
        // Only a test started within the reuse window is handed back when its level is picked again; an older one is
        // not offered, so picking its level gives a new test (the same window as AssignPlacementTestUseCase).
        var open = assignments.findOpen(userId)
                .filter(a -> !a.assignedAt().isBefore(now.minus(reuseWindow)))
                .map(a -> new PlacementAssignmentResult(a.id(), a.pool(), a.packageId(), a.packageVersionId(),
                        Math.max(0, limit - used), next)).orElse(null);
        return new PlacementTestOptionsResult(Arrays.stream(PlacementPool.values())
                .map(pool -> new PlacementTestOptionsResult.PoolOption(pool, catalog.count(pool))).toList(),
                limit, Math.max(0, limit - used), next, current.isPresent(),
                current.map(p -> p.band().value().doubleValue()).orElse(null), open);
    }
}
