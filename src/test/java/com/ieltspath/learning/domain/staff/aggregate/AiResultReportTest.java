package com.ieltspath.learning.domain.staff.aggregate;

import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiResultReportTest {
    private static final Instant NOW = Instant.parse("2026-12-02T08:00:00Z");
    private final UUID learner = UUID.randomUUID();
    private final UUID examiner = UUID.randomUUID();

    private AiResultReport report(AiResultReportReason reason, String note, int cost, UUID ledger) {
        return AiResultReport.open(UUID.randomUUID(), learner, AiResultSubjectType.WRITING_SUBMISSION,
                UUID.randomUUID(), reason, note, cost, ledger, NOW, java.time.Duration.ofHours(72));
    }

    @Test
    void anOpenReportIsPendingAndKeepsWhatTheGradingCharged() {
        UUID ledger = UUID.randomUUID();
        AiResultReport report = report(AiResultReportReason.WRONG_SCORE, "  Band quá thấp  ", 3, ledger);

        assertThat(report.status()).isEqualTo(AiResultReportStatus.PENDING);
        assertThat(report.note()).isEqualTo("Band quá thấp");
        assertThat(report.pointCost()).isEqualTo(3);
        assertThat(report.debitLedgerEntryId()).isEqualTo(ledger);
        assertThat(report.refundedPoints()).isZero();
        assertThat(report.resolutionNote()).isNull();
    }

    @Test
    void aBlankNoteIsNoNoteAndOtherNeedsOne() {
        assertThat(report(AiResultReportReason.OFFENSIVE, "   ", 0, null).note()).isNull();

        assertThatThrownBy(() -> report(AiResultReportReason.OTHER, " ", 0, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ghi chú");
        assertThatThrownBy(() -> report(AiResultReportReason.OTHER, null, 0, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNoteLongerThanAThousandCharactersIsRefused() {
        assertThat(report(AiResultReportReason.OTHER, "x".repeat(1000), 0, null).note()).hasSize(1000);
        assertThatThrownBy(() -> report(AiResultReportReason.OTHER, "x".repeat(1001), 0, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1000");
    }

    @Test
    void acceptingAChargedGradingOwesThePointsBack() {
        AiResultReport report = report(AiResultReportReason.WRONG_SCORE, null, 3, UUID.randomUUID());

        report.accept(examiner, AiResultReportFault.SCORE, "Đã xem lại bài", NOW.plusSeconds(60));

        assertThat(report.status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(report.fault()).isEqualTo(AiResultReportFault.SCORE);
        assertThat(report.refundedPoints()).isEqualTo(3);
        assertThat(report.resolutionNote()).isEqualTo("Đã xem lại bài");
        assertThat(report.resolvedBy()).isEqualTo(examiner);
        assertThat(report.resolvedAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test
    void nothingIsOwedForAFreeGradingOrOneWithoutALedgerEntry() {
        AiResultReport free = report(AiResultReportReason.WRONG_SCORE, null, 0, null);
        AiResultReport unrecorded = report(AiResultReportReason.WRONG_SCORE, null, 3, null);

        free.accept(examiner, AiResultReportFault.SCORE, "Đã ghi nhận", NOW);
        unrecorded.accept(examiner, AiResultReportFault.FEEDBACK, "Đã ghi nhận", NOW);

        assertThat(free.refundedPoints()).isZero();
        assertThat(unrecorded.refundedPoints()).isZero();
        assertThat(free.refundable()).isFalse();
    }

    @Test
    void acceptingForTheFeedbackAlsoRefundsAChargedGrading() {
        AiResultReport report = report(AiResultReportReason.WRONG_FEEDBACK, null, 3, UUID.randomUUID());

        report.accept(examiner, AiResultReportFault.FEEDBACK, "Nhận xét chưa phù hợp", NOW);

        assertThat(report.status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(report.fault()).isEqualTo(AiResultReportFault.FEEDBACK);
        assertThat(report.refundedPoints()).isEqualTo(3);
    }

    @Test
    void acceptingNeedsTheFaultTheExaminerFound() {
        AiResultReport report = report(AiResultReportReason.WRONG_SCORE, null, 3, UUID.randomUUID());

        assertThatThrownBy(() -> report.accept(examiner, null, "Đã xem lại", NOW))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("điểm số hoặc nhận xét");

        assertThat(report.isPending()).isTrue();
        assertThat(report.fault()).isNull();
    }

    @Test
    void dismissingRefundsNothing() {
        AiResultReport report = report(AiResultReportReason.WRONG_SCORE, null, 3, UUID.randomUUID());

        report.dismiss(examiner, "Điểm phù hợp với bài viết", NOW);

        assertThat(report.status()).isEqualTo(AiResultReportStatus.DISMISSED);
        assertThat(report.fault()).isNull();
        assertThat(report.refundedPoints()).isZero();
    }

    @Test
    void aDecisionNeedsANoteAndIsFinal() {
        AiResultReport report = report(AiResultReportReason.WRONG_SCORE, null, 3, UUID.randomUUID());

        assertThatThrownBy(() -> report.accept(examiner, AiResultReportFault.SCORE, "  ", NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(report.status()).isEqualTo(AiResultReportStatus.PENDING);
        assertThat(report.refundedPoints()).isZero();

        report.dismiss(examiner, "Không đổi", NOW);
        assertThatThrownBy(() -> report.accept(examiner, AiResultReportFault.SCORE, "Đổi ý", NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThat(report.status()).isEqualTo(AiResultReportStatus.DISMISSED);
    }
}
