package com.ieltspath.learning.api.staff.controller;

import com.ieltspath.commonsecurity.authorization.LearnerOnly;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.staff.dto.request.CreateAiResultReportRequest;
import com.ieltspath.learning.api.staff.dto.response.AiResultReportPageResponse;
import com.ieltspath.learning.api.staff.dto.response.AiResultReportResponse;
import com.ieltspath.learning.application.staff.usecase.CreateAiResultReportUseCase;
import com.ieltspath.learning.application.staff.usecase.GetAiResultReportUseCase;
import com.ieltspath.learning.application.staff.usecase.ListAiResultReportsUseCase;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** A learner reports an AI grading result and reads the outcome (contract {@code ai-result-report-v1}). */
@RestController
@RequestMapping("/api/learning/ai-result-reports")
@RequiredArgsConstructor
@LearnerOnly
public class AiResultReportController {
    private final CurrentUserProvider currentUser;
    private final CreateAiResultReportUseCase createReport;
    private final GetAiResultReportUseCase getReport;
    private final ListAiResultReportsUseCase listReports;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AiResultReportResponse create(@Valid @RequestBody CreateAiResultReportRequest request) {
        return AiResultReportResponse.from(createReport.execute(currentUser.requireUserId(), request.subjectType(),
                request.subjectId(), request.reason(), request.note()));
    }

    @GetMapping
    public AiResultReportResponse get(@RequestParam("subjectType") AiResultSubjectType subjectType,
                                      @RequestParam("subjectId") UUID subjectId) {
        return AiResultReportResponse.from(getReport.execute(currentUser.requireUserId(), subjectType, subjectId));
    }

    /** The caller's reports, newest first; {@code size} is 1 to 50 and defaults to 20. */
    @GetMapping("/mine")
    public AiResultReportPageResponse mine(@RequestParam(name = "page", defaultValue = "0") int page,
                                           @RequestParam(name = "size", defaultValue = "20") int size) {
        return AiResultReportPageResponse.from(listReports.execute(currentUser.requireUserId(), page, size));
    }
}
