package com.ieltspath.learning.api.staff.dto.response;

import com.ieltspath.learning.application.staff.result.AiResultReportView;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;

import java.time.Instant;
import java.util.UUID;

/** A report of an AI grading result, as the learner and the examiner both see it. */
public record AiResultReportResponse(UUID id, AiResultSubjectType subjectType, UUID subjectId,
                                     AiResultReportReason reason, String note, AiResultReportStatus status,
                                     AiResultReportFault fault, String resolutionNote, int refundedPoints, Instant createdAt, Instant resolvedAt,
                                     Instant dueAt) {
    public static AiResultReportResponse from(AiResultReportView view) {
        return new AiResultReportResponse(view.id(), view.subjectType(), view.subjectId(), view.reason(), view.note(),
                view.status(), view.fault(), view.resolutionNote(), view.refundedPoints(), view.createdAt(), view.resolvedAt(),
                view.dueAt());
    }
}
