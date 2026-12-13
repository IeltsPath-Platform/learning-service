package com.ieltspath.learning.domain.assessment.aggregate;

import com.ieltspath.learning.domain.practice.service.PassMark;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * A final-test code given to a learner for a topic. The first completed attempt of that package version after the
 * assignment consumes it, once; 70% or more passes the topic.
 */
public final class TopicTestAssignment {
    private final UUID id;
    private final UUID userId;
    private final UUID topicId;
    private UUID packageId;
    private UUID packageVersionId;
    private UUID consumedAttemptId;
    private BigDecimal percent;
    private boolean awaitingExaminer;
    private boolean countedFirstTest;

    private TopicTestAssignment(UUID id, UUID userId, UUID topicId, UUID packageId, UUID packageVersionId,
                                UUID consumedAttemptId, BigDecimal percent) {
        this.id = Objects.requireNonNull(id, "id");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.topicId = Objects.requireNonNull(topicId, "topicId");
        this.packageId = Objects.requireNonNull(packageId, "packageId");
        this.packageVersionId = Objects.requireNonNull(packageVersionId, "packageVersionId");
        this.consumedAttemptId = consumedAttemptId;
        this.percent = percent;
    }

    public static TopicTestAssignment assign(UUID id, UUID userId, UUID topicId, UUID packageId,
                                             UUID packageVersionId) {
        return new TopicTestAssignment(id, userId, topicId, packageId, packageVersionId, null, null);
    }

    public static TopicTestAssignment restore(UUID id, UUID userId, UUID topicId, UUID packageId,
                                              UUID packageVersionId, UUID consumedAttemptId, BigDecimal percent) {
        return new TopicTestAssignment(id, userId, topicId, packageId, packageVersionId, consumedAttemptId, percent);
    }

    public static TopicTestAssignment restore(UUID id, UUID userId, UUID topicId, UUID packageId,
                                              UUID packageVersionId, UUID consumedAttemptId, BigDecimal percent,
                                              boolean awaitingExaminer, boolean countedFirstTest) {
        var assignment = restore(id, userId, topicId, packageId, packageVersionId, consumedAttemptId, percent);
        assignment.awaitingExaminer = awaitingExaminer;
        assignment.countedFirstTest = countedFirstTest;
        return assignment;
    }

    /** Consumes the assignment with the attempt's score; returns whether the score passes the topic. */
    public boolean consume(UUID attemptId, BigDecimal percent) {
        if (isConsumed()) throw new IllegalStateException("Assignment is already consumed");
        this.consumedAttemptId = Objects.requireNonNull(attemptId, "attemptId");
        this.percent = Objects.requireNonNull(percent, "percent");
        return PassMark.passesPercent(percent);
    }

    /** Moves an unused code to the version of a package that learners can take now. */
    public void repoint(UUID packageId, UUID packageVersionId) {
        if (isConsumed()) throw new IllegalStateException("Đề kiểm tra này đã được dùng nên không thể đổi.");
        this.packageId = Objects.requireNonNull(packageId, "packageId");
        this.packageVersionId = Objects.requireNonNull(packageVersionId, "packageVersionId");
    }

    public boolean isConsumed() { return consumedAttemptId != null; }

    public boolean consume(UUID attemptId, BigDecimal percent, boolean partial, boolean firstTest) {
        boolean passed = consume(attemptId, percent);
        awaitingExaminer = partial;
        countedFirstTest = firstTest;
        return passed && !partial;
    }

    /** Only an unfinished result of the same consumed attempt can supply its missing score. */
    public boolean updatePendingResult(UUID attemptId, BigDecimal percent, boolean partial) {
        if (!awaitingExaminer || !Objects.equals(consumedAttemptId, attemptId)) {
            throw new IllegalStateException("Bài thi này không còn chờ giáo viên chấm.");
        }
        this.percent = Objects.requireNonNull(percent, "percent");
        awaitingExaminer = partial;
        return !partial && PassMark.passesPercent(percent);
    }

    public boolean awaitingExaminer() { return awaitingExaminer; }
    public boolean countedFirstTest() { return countedFirstTest; }

    public UUID id() { return id; }
    public UUID userId() { return userId; }
    public UUID topicId() { return topicId; }
    public UUID packageId() { return packageId; }
    public UUID packageVersionId() { return packageVersionId; }
    public UUID consumedAttemptId() { return consumedAttemptId; }
    public BigDecimal percent() { return percent; }
}
