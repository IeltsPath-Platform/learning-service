package com.ieltspath.learning.application.staff.result;

import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;

import java.time.Instant;
import java.util.UUID;

/**
 * A report as the learner sees it. {@code fault} is what the examiner found wrong and is null unless the report was
 * accepted; {@code dueAt} is when an examiner should have answered; {@code resolutionNote} is the examiner's note and is null while the report is pending; {@code refundedPoints} is what the accept queued for refund, 0 when nothing was charged or on dismiss.
 */
public record AiResultReportView(UUID id, AiResultSubjectType subjectType, UUID subjectId, AiResultReportReason reason,
                                 String note, AiResultReportStatus status, AiResultReportFault fault,
                                 String resolutionNote, int refundedPoints,
                                 Instant createdAt, Instant resolvedAt, Instant dueAt) {
    public static AiResultReportView of(AiResultReport report) {
        return new AiResultReportView(report.id(), report.subjectType(), report.subjectId(), report.reason(),
                report.note(), report.status(), report.fault(), report.resolutionNote(), report.refundedPoints(), report.createdAt(),
                report.resolvedAt(), report.dueAt());
    }
}
