package com.ieltspath.learning.domain.shared.repository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/** A place reserved while an examiner request may already exist in Assessment. */
public interface ExaminerFallbackRepository {
    record Send(UUID submissionId, UUID userId, String skill, LocalDate day, int originalPointCost,
                int generation, UUID ledgerEntryId, UUID reviewSubmissionId, java.time.Instant closedAt, boolean released,
                java.time.Instant completedAt) {
        public Send(UUID submissionId, UUID userId, String skill, LocalDate day, int originalPointCost) {
            this(submissionId, userId, skill, day, originalPointCost, 1, null, null, null, false, null);
        }
        public boolean open() { return closedAt == null; }
    }
    Optional<Send> find(UUID submissionId);
    Optional<Send> findByReview(UUID userId, UUID reviewSubmissionId);
    boolean hasEarlierAcceptedSend(UUID submissionId, int generation);
    int count(UUID userId, LocalDate day);
    void insert(Send send);
    void release(UUID submissionId, int generation);
    void recordLedger(UUID submissionId, int generation, UUID ledgerEntryId);
    void recordReview(UUID submissionId, int generation, UUID reviewSubmissionId);
    void close(UUID submissionId, int generation, java.time.Instant at);
    void complete(UUID submissionId, int generation, java.time.Instant at);
    java.util.Set<UUID> pendingDispatch(java.util.Collection<UUID> submissionIds);
}
