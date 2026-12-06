package com.ieltspath.learning.api.curriculum.dto.response;

import java.util.UUID;

public record CompletionResponse(UUID lessonId, String status) {}
