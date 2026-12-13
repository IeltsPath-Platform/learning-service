package com.ieltspath.learning.domain.assessment.repository;

import com.ieltspath.learning.domain.assessment.aggregate.CourseTestAssignment;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface CourseTestAssignmentRepository {
    Optional<CourseTestAssignment> findOpen(UUID userId, UUID courseId);
    Optional<CourseTestAssignment> findOpenForAttempt(UUID userId, UUID packageVersionId, Instant completedAt);

    /** Saves the new package of an unconsumed assignment and keeps the version it held before. */
    void repoint(CourseTestAssignment assignment);
    Map<UUID, Instant> lastConsumedAt(UUID userId, UUID courseId);
    void save(CourseTestAssignment assignment);
}
