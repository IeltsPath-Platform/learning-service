package com.ieltspath.learning.domain.staff.aggregate;

import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A learner's report of one AI grading result. It starts PENDING and an examiner moves it once, to ACCEPTED or
 * DISMISSED; neither outcome can be changed. {@code pointCost} and {@code debitLedgerEntryId} are what the reported
 * grading charged, taken when the report is opened, so accepting it refunds the right amount even after the graded
 * submission is gone. {@code fault} is what the examiner found wrong on accept, null otherwise; {@code refundedPoints} is
 * the refund queued on accept, whatever the fault.
 */
public final class AiResultReport {
    public static final int MAX_NOTE_LENGTH = 1000;

    private final UUID id;
    private final UUID userId;
    private final AiResultSubjectType subjectType;
    private final UUID subjectId;
    private final AiResultReportReason reason;
    private final String note;
    private final int pointCost;
    private final UUID debitLedgerEntryId;
    private final Instant createdAt;
    private final Instant dueAt;
    private AiResultReportStatus status;
    private AiResultReportFault fault;
    private String resolutionNote;
    private UUID resolvedBy;
    private Instant resolvedAt;
    private int refundedPoints;

    private AiResultReport(UUID id, UUID userId, AiResultSubjectType subjectType, UUID subjectId,
                           AiResultReportReason reason, String note, int pointCost, UUID debitLedgerEntryId,
                           Instant createdAt, Instant dueAt, AiResultReportStatus status, AiResultReportFault fault,
                           String resolutionNote, UUID resolvedBy, Instant resolvedAt, int refundedPoints) {
        this.id = Objects.requireNonNull(id, "id");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.subjectType = Objects.requireNonNull(subjectType, "subjectType");
        this.subjectId = Objects.requireNonNull(subjectId, "subjectId");
        this.reason = Objects.requireNonNull(reason, "reason");
        this.note = note;
        if (pointCost < 0) throw new IllegalArgumentException("Số điểm đã trừ không được âm.");
        this.pointCost = pointCost;
        this.debitLedgerEntryId = debitLedgerEntryId;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.dueAt = Objects.requireNonNull(dueAt, "dueAt");
        if (!dueAt.isAfter(createdAt)) throw new IllegalArgumentException("Hạn xử lý phải sau lúc gửi báo cáo.");
        this.status = Objects.requireNonNull(status, "status");
        this.fault = fault;
        this.resolutionNote = resolutionNote;
        this.resolvedBy = resolvedBy;
        this.resolvedAt = resolvedAt;
        this.refundedPoints = refundedPoints;
    }

    /**
     * A new PENDING report. A blank note is no note; {@code OTHER} needs one, and no note is longer than
     * {@link #MAX_NOTE_LENGTH}. An examiner should answer it within {@code responseTime}. Not stored yet.
     */
    public static AiResultReport open(UUID id, UUID userId, AiResultSubjectType subjectType, UUID subjectId,
                                      AiResultReportReason reason, String note, int pointCost,
                                      UUID debitLedgerEntryId, Instant now, java.time.Duration responseTime) {
        Objects.requireNonNull(reason, "reason");
        String kept = cleaned(note, "Ghi chú báo cáo");
        if (reason == AiResultReportReason.OTHER && kept == null) {
            throw new IllegalArgumentException("Vui lòng nhập ghi chú khi chọn lý do Khác.");
        }
        return new AiResultReport(id, userId, subjectType, subjectId, reason, kept, pointCost, debitLedgerEntryId, now,
                now.plus(responseTime), AiResultReportStatus.PENDING, null, null, null, null, 0);
    }

    public static AiResultReport restore(UUID id, UUID userId, AiResultSubjectType subjectType, UUID subjectId,
                                         AiResultReportReason reason, String note, AiResultReportStatus status,
                                         AiResultReportFault fault, String resolutionNote, UUID resolvedBy, Instant resolvedAt, int pointCost,
                                         UUID debitLedgerEntryId, int refundedPoints, Instant createdAt, Instant dueAt) {
        return new AiResultReport(id, userId, subjectType, subjectId, reason, note, pointCost, debitLedgerEntryId,
                createdAt, dueAt, status, fault, resolutionNote, resolvedBy, resolvedAt, refundedPoints);
    }

    /** Whether the reported grading charged points that a refund can return. */
    public boolean refundable() {
        return pointCost > 0 && debitLedgerEntryId != null;
    }

    /** PENDING → ACCEPTED for the fault the examiner found; the points of a charged grading are owed back. */
    public void accept(UUID examinerId, AiResultReportFault found, String resolution, Instant now) {
        if (found == null) throw new IllegalArgumentException("Vui lòng chọn lỗi của AI: điểm số hoặc nhận xét.");
        resolve(AiResultReportStatus.ACCEPTED, examinerId, resolution, now);
        fault = found;
        refundedPoints = refundable() ? pointCost : 0;
    }

    /** PENDING → DISMISSED; nothing is refunded. */
    public void dismiss(UUID examinerId, String resolution, Instant now) {
        resolve(AiResultReportStatus.DISMISSED, examinerId, resolution, now);
    }

    private void resolve(AiResultReportStatus outcome, UUID examinerId, String resolution, Instant now) {
        if (status != AiResultReportStatus.PENDING) {
            throw new IllegalStateException("Báo cáo này đã được xử lý.");
        }
        String kept = cleaned(resolution, "Ghi chú xử lý");
        if (kept == null) throw new IllegalArgumentException("Vui lòng nhập ghi chú xử lý gửi tới học viên.");
        this.resolvedBy = Objects.requireNonNull(examinerId, "examinerId");
        this.resolvedAt = Objects.requireNonNull(now, "now");
        this.resolutionNote = kept;
        this.status = outcome;
    }

    private static String cleaned(String text, String label) {
        if (text == null) return null;
        String stripped = text.strip();
        if (stripped.isEmpty()) return null;
        if (stripped.length() > MAX_NOTE_LENGTH) {
            throw new IllegalArgumentException(label + " không được dài quá " + MAX_NOTE_LENGTH + " ký tự.");
        }
        return stripped;
    }

    public boolean isPending() { return status == AiResultReportStatus.PENDING; }
    public UUID id() { return id; }
    public UUID userId() { return userId; }
    public AiResultSubjectType subjectType() { return subjectType; }
    public UUID subjectId() { return subjectId; }
    public AiResultReportReason reason() { return reason; }
    public String note() { return note; }
    public AiResultReportStatus status() { return status; }
    /** Set only on an accepted report. */
    public AiResultReportFault fault() { return fault; }
    public String resolutionNote() { return resolutionNote; }
    public UUID resolvedBy() { return resolvedBy; }
    public Instant resolvedAt() { return resolvedAt; }
    public int pointCost() { return pointCost; }
    public UUID debitLedgerEntryId() { return debitLedgerEntryId; }
    public int refundedPoints() { return refundedPoints; }
    public Instant createdAt() { return createdAt; }
    /** When an examiner should have answered; passing it changes nothing but how the report is shown. */
    public Instant dueAt() { return dueAt; }
}
