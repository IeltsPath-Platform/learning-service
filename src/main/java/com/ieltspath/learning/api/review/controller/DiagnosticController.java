package com.ieltspath.learning.api.review.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.curriculum.dto.request.SubmitExerciseRequest;
import com.ieltspath.learning.api.review.dto.response.DiagnosticProbeResponse;
import com.ieltspath.learning.application.review.result.DiagnosticResult;
import com.ieltspath.learning.application.review.usecase.GetDiagnosticProbeUseCase;
import com.ieltspath.learning.application.review.usecase.GetDiagnosticUseCase;
import com.ieltspath.learning.application.review.usecase.SkipDiagnosticUseCase;
import com.ieltspath.learning.application.review.usecase.SubmitDiagnosticProbeUseCase;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/learning/diagnostics")
@PreAuthorize("hasRole('CUSTOMER')")
public class DiagnosticController {
    private final CurrentUserProvider currentUser;
    private final GetDiagnosticUseCase diagnosis;
    private final GetDiagnosticProbeUseCase probe;
    private final SubmitDiagnosticProbeUseCase submit;
    private final SkipDiagnosticUseCase skip;

    public DiagnosticController(CurrentUserProvider currentUser, GetDiagnosticUseCase diagnosis,
                                GetDiagnosticProbeUseCase probe, SubmitDiagnosticProbeUseCase submit,
                                SkipDiagnosticUseCase skip) {
        this.currentUser = currentUser;
        this.diagnosis = diagnosis;
        this.probe = probe;
        this.submit = submit;
        this.skip = skip;
    }

    @GetMapping("/{sessionId}")
    public DiagnosticResult diagnosis(@PathVariable("sessionId") UUID sessionId) {
        return diagnosis.execute(currentUser.requireUserId(), sessionId);
    }

    @GetMapping("/{sessionId}/probes/{probeId}")
    public DiagnosticProbeResponse probe(@PathVariable("sessionId") UUID sessionId,
                                         @PathVariable("probeId") UUID probeId) {
        return DiagnosticProbeResponse.from(probe.execute(currentUser.requireUserId(), sessionId, probeId));
    }

    @PostMapping("/{sessionId}/probes/{probeId}/submissions")
    public DiagnosticProbeResponse.Submission submit(@PathVariable("sessionId") UUID sessionId,
                                                     @PathVariable("probeId") UUID probeId,
                                                     @Valid @RequestBody SubmitExerciseRequest request) {
        return DiagnosticProbeResponse.Submission.from(submit.execute(currentUser.requireUserId(), sessionId,
                probeId, request.toCommand()));
    }

    @PostMapping("/{sessionId}/skip")
    public DiagnosticResult skip(@PathVariable("sessionId") UUID sessionId) {
        return skip.execute(currentUser.requireUserId(), sessionId);
    }
}
