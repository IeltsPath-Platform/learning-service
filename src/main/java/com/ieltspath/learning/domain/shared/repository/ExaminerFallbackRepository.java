package com.ieltspath.learning.domain.shared.repository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/** A place reserved while an examiner request may already exist in Assessment. */
public interface ExaminerFallbackRepository {
    record Send(UUID submissionId, UUID userId, String skill, LocalDate day, int originalPointCost) {}
    Optional<Send> find(UUID submissionId);
    int count(UUID userId, LocalDate day);
    void insert(Send send);
    void delete(UUID submissionId);
    java.util.Set<UUID> pendingDispatch(java.util.Collection<UUID> submissionIds);
}
