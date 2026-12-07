package com.ieltspath.learning.domain.mockexam.repository;

import com.ieltspath.learning.domain.mockexam.entity.MockExamStart;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MockExamStartRepository {
    Optional<MockExamStart> findByRequestId(UUID requestId);

    /** The start that produced this exam attempt; empty for an attempt that is not a mock exam. */
    Optional<MockExamStart> findByAttemptId(UUID attemptId);

    List<MockExamStart> findPending(UUID userId);

    MockExamStart createPending(UUID userId, UUID packageVersionId, int pointCost, UUID requestId);

    /** Keeps the ledger entry of the fee so a refund can name it. */
    void recordPayment(UUID requestId, UUID ledgerEntryId);

    void markStarted(UUID requestId, UUID attemptId);

    /** Ends a pending start without an exam; false when it was no longer pending. */
    boolean cancel(UUID requestId);
}