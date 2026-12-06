package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.staff.result.AiResultReportPage;
import com.ieltspath.learning.application.staff.result.AiResultReportView;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository.Listing;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * The learner's own reports, newest first, one page at a time. A page costs one query: it asks for one report more than it
 * shows to learn whether another page exists, and reads each result's question in the same statement.
 */
@Service
public class ListAiResultReportsUseCase {
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 50;
    static final int PREVIEW_LENGTH = 160;

    private final AiResultReportRepository reports;

    public ListAiResultReportsUseCase(AiResultReportRepository reports) {
        this.reports = reports;
    }

    /** A page below 0 reads the first and a size outside 1 to {@value #MAX_PAGE_SIZE} is brought into it. */
    @Transactional(readOnly = true)
    public AiResultReportPage execute(UUID userId, int page, int size) {
        int pageNo = Math.max(0, page);
        int pageSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        List<Listing> rows = reports.findByUser(userId, pageSize + 1, pageNo * pageSize);
        boolean hasNext = rows.size() > pageSize;
        List<AiResultReportPage.Item> items = (hasNext ? rows.subList(0, pageSize) : rows).stream()
                .map(row -> new AiResultReportPage.Item(AiResultReportView.of(row.report()), preview(row.promptPreview()),
                        row.attemptId()))
                .toList();
        return new AiResultReportPage(items, pageNo, pageSize, hasNext);
    }

    /** At most {@value #PREVIEW_LENGTH} characters: a longer question is cut and ends with an ellipsis. */
    static String preview(String text) {
        if (text == null) return null;
        String stripped = text.strip();
        if (stripped.isEmpty()) return null;
        return stripped.length() <= PREVIEW_LENGTH ? stripped
                : stripped.substring(0, PREVIEW_LENGTH - 1).stripTrailing() + "…";
    }
}
