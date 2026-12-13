package com.ieltspath.learning.domain.assessment.repository;

import com.ieltspath.learning.domain.assessment.aggregate.TopicTestAssignment;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface TopicTestAssignmentRepository {
    /** The learner's unconsumed assignment for the topic. */
    Optional<TopicTestAssignment> findOpen(UUID userId, UUID topicId);

    /** The newest unconsumed assignment of this package version given before the attempt completed, row-locked. */
    Optional<TopicTestAssignment> findOpenForAttempt(UUID userId, UUID packageVersionId, Instant completedAt);

    /** Saves the new package of an unconsumed assignment and keeps the version it held before. */
    void repoint(TopicTestAssignment assignment);

    /** Latest consumption time of each package the learner has used for the topic. */
    Map<UUID, Instant> lastConsumedAt(UUID userId, UUID topicId);

    /** Inserts a new assignment or records its consumption; a consumed assignment is not changed again. */
    void save(TopicTestAssignment assignment);

    /** Locks the assignment whose first result already consumed it. */
    Optional<TopicTestAssignment> findConsumedBy(UUID userId, UUID attemptId);

    /** Updates only the pending result, preserving the assignment and consumption timestamps. */
    void updateResult(TopicTestAssignment assignment);
}
