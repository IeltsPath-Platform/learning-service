package com.ieltspath.learning.application.assessment.service;

import com.ieltspath.learning.domain.assessment.repository.PlacementAssignmentRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Marks the placement assignment a finished attempt belongs to as completed. It runs in a transaction of its own: a
 * statement that fails inside the consumer's transaction would leave PostgreSQL refusing every later statement and turn
 * the commit into a rollback, taking the learner's new band with it. Here a failure only rolls this step back.
 */
@Component
public class PlacementAssignmentCompleter {
    private final PlacementAssignmentRepository assignments;

    public PlacementAssignmentCompleter(PlacementAssignmentRepository assignments) {
        this.assignments = assignments;
    }

    /**
     * Only an assignment made before the attempt was handed in can be the attempt's, so a result graded late never
     * finishes a newer one; a later version of an attempt already matched changes nothing.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void complete(UUID userId, UUID packageVersionId, UUID attemptId, Instant submittedAt, Instant completedAt) {
        if (assignments.findByUser(userId).stream().anyMatch(done -> attemptId.equals(done.attemptId()))) return;
        Instant handedIn = submittedAt != null ? submittedAt : completedAt;
        assignments.findOpenForResult(userId, packageVersionId, handedIn).ifPresent(assignment -> {
            if (assignment.complete(attemptId, completedAt)) {
                assignments.save(assignment);
            }
        });
    }
}
