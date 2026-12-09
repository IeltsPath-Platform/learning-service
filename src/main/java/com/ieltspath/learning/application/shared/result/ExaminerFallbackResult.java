package com.ieltspath.learning.application.shared.result;

import java.util.UUID;

public record ExaminerFallbackResult(UUID submissionId, String status, int remainingToday) {}
