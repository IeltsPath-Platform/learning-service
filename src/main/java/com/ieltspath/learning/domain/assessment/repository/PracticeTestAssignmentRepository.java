package com.ieltspath.learning.domain.assessment.repository;

import com.ieltspath.learning.domain.assessment.aggregate.PracticeTestAssignment;
import java.time.Instant;
import java.util.*;

public interface PracticeTestAssignmentRepository {
    List<PracticeTestAssignment> findByCourse(UUID userId, UUID courseId);
    Optional<PracticeTestAssignment> find(UUID userId, UUID packageId);
    Optional<PracticeTestAssignment> findOpenForAttempt(UUID userId, UUID packageVersionId, Instant completedAt);
    /** Whether this attempt is the one that counted for a course milestone, so a regrade of it is still course work. */
    boolean isConsumedBy(UUID userId, UUID attemptId);
    void save(PracticeTestAssignment assignment);
    Optional<PracticeTestAssignment> findConsumedBy(UUID userId, UUID attemptId);
    void updateResult(PracticeTestAssignment assignment);
}
