package com.ieltspath.learning.domain.mockexam.entity;

import java.util.UUID;

/** A learner's request to start a mock exam and where it stands. {@code ledgerEntryId} is set once the fee was taken. */
public record MockExamStart(UUID id, UUID userId, UUID packageVersionId, int pointCost, UUID requestId, Status status,
                            UUID ledgerEntryId, UUID attemptId) {
    public enum Status { PENDING, STARTED, CANCELLED }
}