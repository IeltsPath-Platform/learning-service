package com.ieltspath.learning.application.staff.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.learning.AiResultReportCreatedV1;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.service.NameUuid;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportView;
import com.ieltspath.learning.application.staff.service.AiResultReportSettings;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.service.ReportedResult;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A learner reports an AI grading result of their own that is graded, visible to them and recent. One report per result,
 * ever, and a learner sends a limited number in a rolling 24 hours. Everything runs under the learner's lock, so two
 * requests at once cannot both pass the limit; the report and its work item for the examiners are written together. What
 * the grading charged is kept with the report, so a refund is owed correctly even if the graded submission is deleted
 * before it is decided. The report is also written to the outbox as {@code AiResultReportCreated.v1}, so Notification
 * can alert the examiners.
 *
 * <p>The checks run in this order: the result is the learner's, graded, within the age limit, not reported yet, and the
 * learner is within their daily limit.
 */
@Service
public class CreateAiResultReportUseCase {
    private static final Duration LIMIT_WINDOW = Duration.ofHours(24);
    private static final UUID CREATED_EVENT_NAMESPACE =
            NameUuid.v5(NameUuid.DNS_NAMESPACE, "ielts-path:ai_result_report_created");

    private final LearnerLock lock;
    private final AiResultSubjects subjects;
    private final AiResultReportRepository reports;
    private final StaffInsightRepository workItems;
    private final PlacementSpeakingJobStore outbox;
    private final ObjectMapper json;
    private final AiResultReportSettings settings;
    private final Clock clock;

    @Autowired
    public CreateAiResultReportUseCase(LearnerLock lock, AiResultSubjects subjects, AiResultReportRepository reports,
                                       StaffInsightRepository workItems, PlacementSpeakingJobStore outbox,
                                       ObjectMapper json, AiResultReportSettings settings) {
        this(lock, subjects, reports, workItems, outbox, json, settings, Clock.systemUTC());
    }

    CreateAiResultReportUseCase(LearnerLock lock, AiResultSubjects subjects, AiResultReportRepository reports,
                                StaffInsightRepository workItems, PlacementSpeakingJobStore outbox, ObjectMapper json,
                                AiResultReportSettings settings, Clock clock) {
        this.lock = lock;
        this.subjects = subjects;
        this.reports = reports;
        this.workItems = workItems;
        this.outbox = outbox;
        this.json = json;
        this.settings = settings;
        this.clock = clock;
    }

    @Transactional
    public AiResultReportView execute(UUID userId, AiResultSubjectType type, UUID subjectId,
                                      AiResultReportReason reason, String note) {
        lock.lock(userId);
        ReportedResult reported = subjects.find(userId, type, subjectId).orElseThrow(() ->
                new AiResultReportException(404, "AI_RESULT_NOT_FOUND", "Không tìm thấy kết quả chấm này."));
        if (!reported.reportable()) {
            throw new AiResultReportException(409, "AI_RESULT_NOT_REPORTABLE",
                    "Kết quả này chưa có điểm do AI chấm nên chưa thể báo cáo.");
        }
        Instant now = clock.instant();
        Instant gradedAt = reported.gradedAt();
        if (gradedAt != null && gradedAt.isBefore(now.minus(Duration.ofDays(settings.maxAgeDays())))) {
            throw new AiResultReportException(409, "AI_RESULT_TOO_OLD",
                    "Chỉ báo cáo được kết quả chấm trong " + settings.maxAgeDays() + " ngày gần đây.");
        }
        // The result is the caller's, so a report of it is the caller's too.
        reports.findBySubject(type, subjectId).ifPresent(existing -> { throw alreadyReported(existing.id()); });
        if (reports.countSentSince(userId, now.minus(LIMIT_WINDOW)) >= settings.dailyLimit()) {
            throw new AiResultReportException(429, "AI_RESULT_REPORT_LIMIT",
                    "Bạn đã gửi " + settings.dailyLimit() + " báo cáo trong 24 giờ qua. Hãy thử lại sau.");
        }
        AiResultReport report;
        try {
            report = AiResultReport.open(UUID.randomUUID(), userId, type, subjectId, reason, note,
                    reported.pointCost(), reported.debitLedgerEntryId(), now, settings.responseTime());
        } catch (IllegalArgumentException invalid) {
            throw new AiResultReportException(400, null, invalid.getMessage());
        }
        if (!reports.insert(report)) {
            throw alreadyReported(reports.findBySubject(type, subjectId).map(AiResultReport::id).orElse(null));
        }
        workItems.addWorkItem(Queue.EXAMINER, WorkKind.AI_RESULT_REPORT, userId, report.id(),
                "{\"subjectType\":\"" + type + "\",\"reason\":\"" + reason + "\",\"dueAt\":\"" + report.dueAt()
                        + "\"}");
        alertExaminers(report);
        return AiResultReportView.of(report);
    }

    /** The id of the created event of a report: the same report always names the same event. */
    public static UUID createdEventId(UUID reportId) {
        return NameUuid.v5(CREATED_EVENT_NAMESPACE, reportId.toString());
    }

    /** Writes the new report to the outbox in this transaction; the relay sends it and Notification alerts examiners. */
    private void alertExaminers(AiResultReport report) {
        UUID eventId = createdEventId(report.id());
        var event = new AiResultReportCreatedV1(eventId, report.id(), report.userId(), report.subjectType().name(),
                report.reason().name(), report.createdAt(), report.dueAt());
        try {
            outbox.appendOutbox(eventId, AiResultReportCreatedV1.EVENT_TYPE, json.writeValueAsString(event),
                    report.createdAt());
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Báo cáo không ghi được vào hàng đợi gửi.", failure);
        }
    }

    private static AiResultReportException alreadyReported(UUID reportId) {
        return new AiResultReportException(409, "AI_RESULT_ALREADY_REPORTED",
                "Bạn đã báo cáo kết quả này rồi.", reportId == null ? Map.of() : Map.of("reportId", reportId.toString()));
    }
}
