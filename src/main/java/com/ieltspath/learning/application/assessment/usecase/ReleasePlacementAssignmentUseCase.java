package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.assessment.port.PlacementAttempts;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.service.RemoteReads;
import com.ieltspath.learning.domain.assessment.aggregate.PlacementAssignment;
import com.ieltspath.learning.domain.assessment.repository.PlacementAssignmentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.UUID;

@Service
public class ReleasePlacementAssignmentUseCase {
    private final PlacementAssignmentRepository assignments;
    private final LearnerLock lock;
    private final PlacementAttempts attempts;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @Autowired
    public ReleasePlacementAssignmentUseCase(PlacementAssignmentRepository assignments, LearnerLock lock,
                                             PlacementAttempts attempts, TransactionTemplate transaction) {
        this(assignments, lock, attempts, transaction, Clock.systemUTC());
    }
    ReleasePlacementAssignmentUseCase(PlacementAssignmentRepository assignments, LearnerLock lock,
                                      PlacementAttempts attempts, TransactionTemplate transaction, Clock clock) {
        this.assignments = assignments; this.lock = lock; this.attempts = attempts; this.transaction = transaction;
        this.clock = clock;
    }

    /**
     * Gives the slot back for a test that was not taken. A submitted one stays: Assessment counts that attempt, and its
     * result finishes this assignment. Assessment is asked outside the transaction.
     */
    public void execute(UUID userId, UUID assignmentId) {
        RemoteReads.run(transaction, reads -> {
            lock.lock(userId);
            var assignment = assignments.findOwnedOpen(userId, assignmentId).orElseThrow(() ->
                    new LearningRequestException(404, "PLACEMENT_ASSIGNMENT_NOT_FOUND",
                            "Không tìm thấy lượt giao bài kiểm tra đầu vào."));
            var latest = reads.get(RemoteReads.key("latestPlacementAttempt"), attempts::latest);
            if (latest.filter(attempt -> submittedFor(assignment, attempt)).isPresent()) {
                throw new LearningRequestException(409, "PLACEMENT_ALREADY_SUBMITTED",
                        "Bài kiểm tra này đã được nộp nên không thể bỏ lượt. Vui lòng chờ kết quả rồi thử lại.");
            }
            assignment.release(clock.instant());
            assignments.save(assignment);
            return null;
        });
    }

    private static boolean submittedFor(PlacementAssignment assignment, PlacementAttempts.Attempt attempt) {
        return "SUBMITTED".equals(attempt.status())
                && assignment.packageVersionId().equals(attempt.packageVersionId())
                && attempt.submittedAt() != null && !attempt.submittedAt().isBefore(assignment.assignedAt());
    }
}
