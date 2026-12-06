package com.ieltspath.learning.application.staff.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.learning.AiResultReportResolvedV1;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.service.NameUuid;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportView;
import com.ieltspath.learning.application.staff.service.AiResultEvidenceDrop;
import com.ieltspath.learning.application.staff.service.AiResultReviewEffects;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.service.ReportedResult;
import com.ieltspath.learning.domain.gamification.repository.RewardGrantRepository;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportDecision;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * An examiner accepts or dismisses a report; either way the report is decided once, the work item is closed, and the
 * decision is written to the outbox as {@code AiResultReportResolved.v1} so the learner is told. Accepting names the fault
 * and, in the same transaction under the learner's lock, queues the refund of the points the grading charged. For a wrong
 * {@code SCORE} it also takes back the mastery evidence the reported grading wrote, rebuilds the learner's profiles, and
 * cancels or releases the reviews that grading raised; for wrong {@code FEEDBACK} the score stands, so evidence, mastery
 * and reviews stay. A report never changes the band, test score, topic completion, course score, placement band, XP,
 * streak, quests, badges or the Practice pass.
 */
@Service
public class ResolveAiResultReportUseCase {
    static final String REFUND_REASON = "AI_GRADING_REFUND";
    private static final UUID REFUND_NAMESPACE = NameUuid.v5(NameUuid.DNS_NAMESPACE, "ielts-path:ai_grading_refund");
    private static final UUID RESOLVED_EVENT_NAMESPACE =
            NameUuid.v5(NameUuid.DNS_NAMESPACE, "ielts-path:ai_result_report_resolved");

    private final LearnerLock lock;
    private final AiResultReportRepository reports;
    private final AiResultSubjects subjects;
    private final AiResultEvidenceDrop evidenceDrop;
    private final AiResultReviewEffects reviewEffects;
    private final MasteryProfileUpdater profiles;
    private final RewardGrantRepository rewards;
    private final StaffInsightRepository workItems;
    private final PlacementSpeakingJobStore outbox;
    private final ObjectMapper json;
    private final Clock clock = Clock.systemUTC();

    public ResolveAiResultReportUseCase(LearnerLock lock, AiResultReportRepository reports, AiResultSubjects subjects,
                                        AiResultEvidenceDrop evidenceDrop, AiResultReviewEffects reviewEffects,
                                        MasteryProfileUpdater profiles, RewardGrantRepository rewards,
                                        StaffInsightRepository workItems, PlacementSpeakingJobStore outbox,
                                        ObjectMapper json) {
        this.lock = lock;
        this.reports = reports;
        this.subjects = subjects;
        this.evidenceDrop = evidenceDrop;
        this.reviewEffects = reviewEffects;
        this.profiles = profiles;
        this.rewards = rewards;
        this.workItems = workItems;
        this.outbox = outbox;
        this.json = json;
    }

    /** The id of the refund grant of a report: the same report always names the same grant, so a refund is paid once. */
    public static UUID refundGrantId(UUID reportId) {
        return NameUuid.v5(REFUND_NAMESPACE, reportId.toString());
    }

    /** The id of the decision event of a report: a report is decided once, so its event is sent once. */
    public static UUID resolvedEventId(UUID reportId) {
        return NameUuid.v5(RESOLVED_EVENT_NAMESPACE, reportId.toString());
    }

    @Transactional
    public AiResultReportView execute(UUID examinerId, UUID reportId, AiResultReportDecision decision,
                                      AiResultReportFault fault, String note) {
        UUID learnerId = reports.findById(reportId).map(AiResultReport::userId).orElseThrow(
                () -> new AiResultReportException(404, "AI_RESULT_REPORT_NOT_FOUND", "Không tìm thấy báo cáo này."));
        // The learner's lock first, then the report's row, as every write of a learner is ordered.
        lock.lock(learnerId);
        AiResultReport report = reports.findForUpdate(reportId).orElseThrow(
                () -> new AiResultReportException(404, "AI_RESULT_REPORT_NOT_FOUND", "Không tìm thấy báo cáo này."));
        if (!report.isPending()) throw resolved();
        Instant now = clock.instant();
        try {
            if (decision == AiResultReportDecision.ACCEPT) report.accept(examinerId, fault, note, now);
            else report.dismiss(examinerId, note, now);
        } catch (IllegalArgumentException invalid) {
            throw new AiResultReportException(400, null, invalid.getMessage());
        }
        if (!reports.saveResolution(report)) throw resolved();
        // The graded submission may be gone (retention); the refund and the event need only what the report kept, and the
        // Assessment attempt of an essay is read from where Learning stored it.
        boolean takesBackScore = report.fault() == AiResultReportFault.SCORE;
        boolean namesAttempt = report.subjectType() == AiResultSubjectType.ASSESSMENT_ESSAY
                || report.subjectType() == AiResultSubjectType.PLACEMENT_SPEAKING;
        Optional<ReportedResult> reported = takesBackScore || namesAttempt
                ? subjects.find(learnerId, report.subjectType(), report.subjectId()) : Optional.empty();
        if (takesBackScore) reported.ifPresent(result -> takeBackScore(learnerId, result));
        if (report.refundedPoints() > 0) {
            rewards.enqueue(refundGrantId(report.id()), learnerId, REFUND_REASON,
                    report.debitLedgerEntryId().toString(), report.refundedPoints());
        }
        workItems.completeWorkItem(WorkKind.AI_RESULT_REPORT, report.id(), examinerId, decision.name());
        tellLearner(report, reported.map(ReportedResult::attemptId).orElse(null));
        return AiResultReportView.of(report);
    }

    private void takeBackScore(UUID learnerId, ReportedResult reported) {
        Set<UUID> lost = evidenceDrop.drop(learnerId, reported);
        if (!lost.isEmpty()) profiles.rebuild(learnerId, lost);
        reviewEffects.apply(learnerId, reported, lost);
    }

    /** Writes the decision to the outbox in this transaction; the relay sends it and Notification tells the learner. */
    private void tellLearner(AiResultReport report, UUID attemptId) {
        UUID eventId = resolvedEventId(report.id());
        var event = new AiResultReportResolvedV1(eventId, report.id(), report.userId(), report.subjectType().name(),
                report.subjectId(), attemptId, report.status().name(),
                report.fault() == null ? null : report.fault().name(), report.refundedPoints(), report.resolutionNote(),
                report.resolvedAt());
        try {
            outbox.appendOutbox(eventId, AiResultReportResolvedV1.EVENT_TYPE, json.writeValueAsString(event),
                    report.resolvedAt());
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Quyết định về báo cáo không ghi được vào hàng đợi gửi.", failure);
        }
    }

    private static AiResultReportException resolved() {
        return new AiResultReportException(409, "AI_RESULT_REPORT_RESOLVED", "Báo cáo này đã được xử lý.");
    }
}
