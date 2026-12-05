package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.review.result.DiagnosticResult;
import com.ieltspath.learning.application.review.service.DiagnosticFlow;
import com.ieltspath.learning.application.review.service.DiagnosticPreparation;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.domain.review.repository.DiagnosticRepository;
import com.ieltspath.learning.domain.review.vo.DiagnosticProbe;
import com.ieltspath.learning.domain.review.vo.DiagnosticSession;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/** Closes a diagnosis after at least one probe has been answered. */
@Service
public class SkipDiagnosticUseCase {
    private final LearnerLock lock;
    private final DiagnosticRepository diagnostics;
    private final DiagnosticPreparation preparation;
    private final DiagnosticFlow flow;
    private final GetDiagnosticUseCase getDiagnostic;
    private final TransactionTemplate transaction;

    public SkipDiagnosticUseCase(LearnerLock lock, DiagnosticRepository diagnostics,
                                 DiagnosticPreparation preparation, DiagnosticFlow flow,
                                 GetDiagnosticUseCase getDiagnostic,
                                 PlatformTransactionManager transactionManager) {
        this.lock = lock;
        this.diagnostics = diagnostics;
        this.preparation = preparation;
        this.flow = flow;
        this.getDiagnostic = getDiagnostic;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public DiagnosticResult execute(UUID userId, UUID sessionId) {
        diagnostics.findSession(userId, sessionId).orElseThrow(SkipDiagnosticUseCase::notFound);
        DiagnosticFlow.Prepared described = preparation.describeOnly();
        transaction.executeWithoutResult(status -> {
            lock.lock(userId);
            DiagnosticSession session = diagnostics.findSession(userId, sessionId)
                    .orElseThrow(SkipDiagnosticUseCase::notFound);
            if (!session.probing()) return;
            boolean answered = diagnostics.findProbes(sessionId).stream()
                    .anyMatch(probe -> probe.status() == DiagnosticProbe.Status.ANSWERED);
            if (!answered) {
                throw new LearningRequestException(409, "DIAGNOSIS_PROBE_REQUIRED",
                        "Vui lòng trả lời ít nhất một câu hỏi kiểm tra chẩn đoán trước khi bỏ qua.");
            }
            flow.skip(session, described.directory());
        });
        return getDiagnostic.execute(userId, sessionId);
    }

    private static LearningRequestException notFound() {
        return new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy phiên chẩn đoán.");
    }
}
