package com.ieltspath.learning.api.assessment.dto.response;

import com.ieltspath.learning.application.assessment.result.PlacementTestResult;

import java.util.UUID;

public record PlacementTestResponse(UUID packageId, UUID packageVersionId) {
    public static PlacementTestResponse from(PlacementTestResult result) {
        return new PlacementTestResponse(result.packageId(), result.packageVersionId());
    }
}
