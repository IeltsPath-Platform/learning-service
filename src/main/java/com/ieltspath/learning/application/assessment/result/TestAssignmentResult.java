package com.ieltspath.learning.application.assessment.result;

import java.util.UUID;

public record TestAssignmentResult(UUID assignmentId, UUID packageId, UUID packageVersionId) {}
