package com.ieltspath.learning.application.usecase;

import com.ieltspath.learning.application.exception.AiResultReportException;
import com.ieltspath.learning.application.result.AiResultReportDetail;
import com.ieltspath.learning.application.result.AiResultReportView;
import com.ieltspath.learning.application.service.AiResultSubjects;
import com.ieltspath.learning.application.service.ReportedResult;
import com.ieltspath.learning.domain.aggregate.AiResultReport;
import com.ieltspath.learning.domain.repository.AiResultReportRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * What an examiner reads to decide a report: the report with the learner's text and the AI result as stored. When the
 * graded submission no longer exists (retention removed it), only the report is returned.
 */
@Service
public class GetAiResultReportDetailUseCase {
    private final AiResultReportRepository reports;
    private final AiResultSubjects subjects;

    public GetAiResultReportDetailUseCase(AiResultReportRepository reports, AiResultSubjects subjects) {
        this.reports = reports;
        this.subjects = subjects;
    }

    @Transactional(readOnly = true)
    public AiResultReportDetail execute(UUID reportId) {
        AiResultReport report = reports.findById(reportId).orElseThrow(() ->
                new AiResultReportException(404, "AI_RESULT_REPORT_NOT_FOUND", "Không tìm thấy báo cáo này."));
        ReportedResult.Display shown = subjects.find(report.userId(), report.subjectType(), report.subjectId())
                .map(ReportedResult::display).orElse(null);
        return new AiResultReportDetail(AiResultReportView.of(report), report.userId(),
                shown == null ? null : shown.question(), shown == null ? null : shown.text(),
                shown == null ? null : shown.overallBand(), shown == null ? null : shown.result());
    }
}
