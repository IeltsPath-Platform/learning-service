package com.ieltspath.learning.api.staff.dto.response;

import com.ieltspath.learning.application.staff.result.AiResultReportDetail;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * The report view plus what an examiner reads to decide it. {@code text}, {@code overallBand} and {@code result} are null
 * when the graded submission no longer exists.
 */
public record AiResultReportDetailResponse(UUID id, AiResultSubjectType subjectType, UUID subjectId,
                                           AiResultReportReason reason, String note, AiResultReportStatus status,
                                           AiResultReportFault fault, String resolutionNote, int refundedPoints, Instant createdAt,
                                           Instant resolvedAt, UUID learnerId, String question, String text,
                                           BigDecimal overallBand, Object result) {
    public static AiResultReportDetailResponse from(AiResultReportDetail detail) {
        var report = detail.report();
        return new AiResultReportDetailResponse(report.id(), report.subjectType(), report.subjectId(),
                report.reason(), report.note(), report.status(), report.fault(), report.resolutionNote(), report.refundedPoints(),
                report.createdAt(), report.resolvedAt(), detail.learnerId(), detail.question(), detail.text(),
                detail.overallBand(), detail.result());
    }
}
