package com.ieltspath.learning.api.staff.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.staff.dto.request.ResolveAiResultReportRequest;
import com.ieltspath.learning.api.staff.dto.response.AiResultReportDetailResponse;
import com.ieltspath.learning.api.staff.dto.response.AiResultReportResponse;
import com.ieltspath.learning.application.staff.usecase.GetAiResultReportDetailUseCase;
import com.ieltspath.learning.application.staff.usecase.ResolveAiResultReportUseCase;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Examiners read and decide the AI result reports of the work queue (contract {@code ai-result-report-v1}). */
@RestController
@RequestMapping("/api/learning/admin/ai-result-reports")
@RequiredArgsConstructor
@PreAuthorize("hasRole('EXAMINER')")
public class AiResultReportAdminController {
    private final CurrentUserProvider currentUser;
    private final GetAiResultReportDetailUseCase getDetail;
    private final ResolveAiResultReportUseCase resolve;

    @GetMapping("/{id}")
    public AiResultReportDetailResponse detail(@PathVariable("id") UUID id) {
        return AiResultReportDetailResponse.from(getDetail.execute(id));
    }

    @PostMapping("/{id}/resolution")
    public AiResultReportResponse resolution(@PathVariable("id") UUID id,
                                             @Valid @RequestBody ResolveAiResultReportRequest request) {
        return AiResultReportResponse.from(resolve.execute(currentUser.requireUserId(), id, request.decision(),
                request.fault(), request.note()));
    }
}
