package com.ieltspath.learning.domain.assessment.aggregate;

import com.ieltspath.learning.domain.shared.vo.BandLevel;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** The latest placement estimate; it recommends courses without changing learner progress. */
public final class LearnerPlacement {
    private final UUID userId;
    private BandLevel band;
    private UUID attemptId;
    private Instant completedAt;
    /** When the attempt was handed in; null for an estimate recorded before results carried it. */
    private Instant submittedAt;
    private Instant updatedAt;

    private LearnerPlacement(UUID userId, BandLevel band, UUID attemptId, Instant submittedAt, Instant completedAt,
                             Instant updatedAt) {
        this.userId = Objects.requireNonNull(userId, "userId");
        this.band = Objects.requireNonNull(band, "band");
        this.attemptId = Objects.requireNonNull(attemptId, "attemptId");
        this.submittedAt = submittedAt;
        this.completedAt = Objects.requireNonNull(completedAt, "completedAt");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public static LearnerPlacement create(UUID userId, BandLevel band, UUID attemptId, Instant submittedAt,
                                          Instant completedAt) {
        return new LearnerPlacement(userId, band, attemptId, submittedAt, completedAt, Instant.now());
    }

    public static LearnerPlacement restore(UUID userId, BandLevel band, UUID attemptId, Instant submittedAt,
                                           Instant completedAt, Instant updatedAt) {
        return new LearnerPlacement(userId, band, attemptId, submittedAt, completedAt, updatedAt);
    }

    /**
     * A regrade of the current attempt, or an attempt handed in later, may replace the estimate. An older attempt graded
     * late does not, although its result is completed after the newer one.
     */
    public boolean record(BandLevel band, UUID attemptId, Instant submittedAt, Instant completedAt) {
        Objects.requireNonNull(band, "band");
        Objects.requireNonNull(attemptId, "attemptId");
        Objects.requireNonNull(completedAt, "completedAt");
        boolean sameAttempt = this.attemptId.equals(attemptId);
        if (!sameAttempt && !takenAt(submittedAt, completedAt).isAfter(takenAt(this.submittedAt, this.completedAt))) {
            return false;
        }
        this.band = band;
        this.attemptId = attemptId;
        this.submittedAt = submittedAt != null || !sameAttempt ? submittedAt : this.submittedAt;
        this.completedAt = completedAt;
        this.updatedAt = Instant.now();
        return true;
    }

    private static Instant takenAt(Instant submittedAt, Instant completedAt) {
        return submittedAt != null ? submittedAt : completedAt;
    }

    public UUID userId() { return userId; }
    public BandLevel band() { return band; }
    public UUID attemptId() { return attemptId; }
    public Instant submittedAt() { return submittedAt; }
    public Instant completedAt() { return completedAt; }
    public Instant updatedAt() { return updatedAt; }
}
