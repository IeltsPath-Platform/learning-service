package com.ieltspath.learning.application.usecase;

import com.ieltspath.learning.application.exception.AiResultReportException;
import com.ieltspath.learning.application.result.AiResultReportView;
import com.ieltspath.learning.domain.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.vo.AiResultSubjectType;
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
