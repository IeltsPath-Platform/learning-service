package com.ieltspath.learning.api.assessment.dto.request;

import jakarta.validation.constraints.NotNull;

public record PlacementAssignmentRequest(@NotNull String pool) {}
