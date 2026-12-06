package com.ieltspath.learning.domain.staff.vo;

import java.time.Instant;
import java.util.UUID;

/** Records of the staff side: learner flags and the work items made from them. */
public final class StaffRecords {
    private StaffRecords() {}

    public enum FlagKind { TOO_FAST_HIGH_SCORE, BURST_SUBMISSIONS, DUPLICATE_ESSAY, INACTIVE }

    public enum FlagStatus { OPEN, CONFIRMED, DISMISSED }

    /** {@code evidence} is a JSON object explaining why the flag was raised. */
    public record LearnerFlag(UUID id, UUID userId, FlagKind kind, String evidence, FlagStatus status, UUID reviewedBy,
                              String note, Instant createdAt, Instant reviewedAt) {}

    public enum Queue { EXAMINER }

    public enum WorkKind {
        MID_COURSE_REMEDIATION, POST_COURSE_REMEDIATION, LEARNER_FLAG,
        /** A learner's report of an AI grading result; the subject is the report. */
        AI_RESULT_REPORT
    }

    public enum WorkStatus { OPEN, IN_PROGRESS, DONE }

    /** {@code subjectRef} is what the work is about (a flag, a remediation or a report); {@code detail} is JSON. */
    public record WorkItem(UUID id, Queue queue, WorkKind kind, UUID subjectUserId, UUID subjectRef, String detail,
                           WorkStatus status, UUID assigneeId, String action, String result, String note,
                           boolean noteVisibleToLearner, Instant createdAt, Instant updatedAt) {}
}
