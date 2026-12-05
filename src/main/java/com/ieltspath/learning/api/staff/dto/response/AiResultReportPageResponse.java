package com.ieltspath.learning.api.staff.dto.response;

import com.ieltspath.learning.application.staff.result.AiResultReportPage;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One page of the learner's reports, newest first; {@code hasNext} says whether another page follows. */
public record AiResultReportPageResponse(List<Item> items, int page, int size, boolean hasNext) {
    /**
     * The report view with the start of the question or test title of the result, so a list needs no other call;
     * {@code attemptId} is the Assessment attempt of a test essay, null for any other result.
     */
    public record Item(UUID id, AiResultSubjectType subjectType, UUID subjectId, AiResultReportReason reason, String note,
                       AiResultReportStatus status, AiResultReportFault fault, String resolutionNote,
                       int refundedPoints, Instant createdAt, Instant resolvedAt, String promptPreview, UUID attemptId) {
        static Item from(AiResultReportPage.Item item) {
            var report = item.report();
            return new Item(report.id(), report.subjectType(), report.subjectId(), report.reason(), report.note(),
                    report.status(), report.fault(), report.resolutionNote(), report.refundedPoints(),
                    report.createdAt(), report.resolvedAt(), item.promptPreview(), item.attemptId());
        }
    }

    public static AiResultReportPageResponse from(AiResultReportPage page) {
        return new AiResultReportPageResponse(page.items().stream().map(Item::from).toList(), page.page(), page.size(),
                page.hasNext());
    }
}
