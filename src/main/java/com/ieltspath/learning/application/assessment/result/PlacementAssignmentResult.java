package com.ieltspath.learning.application.assessment.result;

import com.ieltspath.learning.domain.assessment.vo.PlacementPool;

import java.time.Instant;
import java.util.UUID;

public record PlacementAssignmentResult(UUID assignmentId, PlacementPool pool, UUID packageId,
                                         UUID packageVersionId, int retakesLeft, Instant nextRetakeAt) {}
