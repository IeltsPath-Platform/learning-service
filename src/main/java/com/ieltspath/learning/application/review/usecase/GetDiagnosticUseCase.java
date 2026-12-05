package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.mastery.service.KnowledgePointDirectory;
import com.ieltspath.learning.application.review.result.DiagnosticResult.Point;
import com.ieltspath.learning.application.review.result.DiagnosticResult.ProbeRow;
import com.ieltspath.learning.application.review.result.DiagnosticResult;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.domain.review.repository.DiagnosticRepository;
import com.ieltspath.learning.domain.review.vo.DiagnosticProbe;
import com.ieltspath.learning.domain.review.vo.DiagnosticSession;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A diagnosis with its probes as a matrix of knowledge point against result, and its conclusion once reached. */
@Service
public class GetDiagnosticUseCase {
    private final DiagnosticRepository diagnostics;
    private final KnowledgePointDirectory directory;

    public GetDiagnosticUseCase(DiagnosticRepository diagnostics, KnowledgePointDirectory directory) {
        this.diagnostics = diagnostics;
        this.directory = directory;
    }

    public DiagnosticResult execute(UUID userId, UUID sessionId) {
        DiagnosticSession session = diagnostics.findSession(userId, sessionId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy phiên chẩn đoán."));
        Map<UUID, KnowledgePointDirectory.Entry> described = directory.describeForDisplay();
        List<ProbeRow> rows = diagnostics.findProbes(sessionId).stream().map(probe -> new ProbeRow(probe.id(),
                point(described, probe.knowledgePointId()), probe.parentKnowledgePointId(), probe.depth(),
                probe.status().name(), probe.correct(), probe.total(), outcome(probe))).toList();
        List<Point> conclusion = session.conclusionKnowledgePointIds().stream()
                .map(kp -> point(described, kp)).toList();
        boolean rootIsGap = session.conclusionKnowledgePointIds().size() == 1
                && session.conclusionKnowledgePointIds().contains(session.rootKnowledgePointId());
        if (session.conclusionKind() != null) {
            rootIsGap = session.conclusionKind() == DiagnosticSession.ConclusionKind.ROOT_IS_GAP;
        }
        return new DiagnosticResult(session.id(), session.rootReviewId(), session.rootKnowledgePointId(),
                session.status().name(), session.conclusionKind() == null ? null : session.conclusionKind().name(),
                rows, conclusion, !session.probing() && rootIsGap,
                diagnostics.pendingWaitingOn(session.rootReviewId()));
    }

    private static Point point(Map<UUID, KnowledgePointDirectory.Entry> described, UUID kp) {
        KnowledgePointDirectory.Entry entry = described.getOrDefault(kp, KnowledgePointDirectory.Entry.UNKNOWN);
        return new Point(kp, entry.code(), entry.name());
    }

    private static String outcome(DiagnosticProbe probe) {
        return switch (probe.status()) {
            case OPEN -> null;
            case NO_SET -> "UNKNOWN";
            case SKIPPED -> "UNKNOWN";
            case ANSWERED -> Boolean.TRUE.equals(probe.passed()) ? "PASSED" : "FAILED";
        };
    }
}
