package com.ieltspath.learning.application.study.result;

import java.util.UUID;

public record StudyContextResult(String sourceType, UUID sourceId, UUID courseId) {}
