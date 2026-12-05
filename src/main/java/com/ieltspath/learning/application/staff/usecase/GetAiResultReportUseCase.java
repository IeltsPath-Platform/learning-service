package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportView;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** The learner's report of a result, if any. Another learner's report is not found. */
@Service
public class GetAiResultReportUseCase {
    private final AiResultReportRepository reports;

    public GetAiResultReportUseCase(AiResultReportRepository reports) {
        this.reports = reports;
    }

    @Transactional(readOnly = true)
    public AiResultReportView execute(UUID userId, AiResultSubjectType type, UUID subjectId) {
        return reports.findBySubject(type, subjectId).filter(report -> report.userId().equals(userId))
                .map(AiResultReportView::of)
                .orElseThrow(() -> new AiResultReportException(404, "AI_RESULT_REPORT_NOT_FOUND",
                        "Bạn chưa báo cáo kết quả này."));
    }
}
