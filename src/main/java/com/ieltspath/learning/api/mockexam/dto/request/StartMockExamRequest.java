package com.ieltspath.learning.api.mockexam.dto.request;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record StartMockExamRequest(@NotNull UUID packageVersionId) {}