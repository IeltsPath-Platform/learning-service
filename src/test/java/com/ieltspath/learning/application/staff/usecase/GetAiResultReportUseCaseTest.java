package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportView;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GetAiResultReportUseCaseTest {
    private final AiResultReportRepository reports = mock(AiResultReportRepository.class);
    private final GetAiResultReportUseCase useCase = new GetAiResultReportUseCase(reports);
    private final UUID learner = UUID.randomUUID();
    private final UUID subjectId = UUID.randomUUID();

    private AiResultReport accepted(UUID owner) {
        AiResultReport report = AiResultReport.open(UUID.randomUUID(), owner, AiResultSubjectType.WRITING_SUBMISSION,
                subjectId, AiResultReportReason.WRONG_SCORE, "Band thấp", 3, UUID.randomUUID(),
                Instant.parse("2026-12-02T08:00:00Z"), java.time.Duration.ofHours(72));
        report.accept(UUID.randomUUID(), AiResultReportFault.SCORE, "Đã xem lại", Instant.parse("2026-12-02T09:00:00Z"));
        return report;
    }

    @Test
    void aResultWithoutAReportIsNotFoundWithItsStableCodeAndAVietnameseMessage() {
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .isInstanceOfSatisfying(AiResultReportException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(404);
                    assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_REPORT_NOT_FOUND");
                    assertThat(error.getMessage()).isEqualTo("Bạn chưa báo cáo kết quả này.");
                });
    }

    @Test
    void aReportShowsItsStatusFaultNoteAndRefund() {
        AiResultReport report = accepted(learner);
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.of(report));

        AiResultReportView view = useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId);

        assertThat(view.id()).isEqualTo(report.id());
        assertThat(view.status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(view.fault()).isEqualTo(AiResultReportFault.SCORE);
        assertThat(view.refundedPoints()).isEqualTo(3);
        assertThat(view.resolutionNote()).isEqualTo("Đã xem lại");
        assertThat(view.note()).isEqualTo("Band thấp");
        assertThat(view.resolvedAt()).isEqualTo(Instant.parse("2026-12-02T09:00:00Z"));
    }

    @Test
    void anotherLearnersReportIsNotFound() {
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(accepted(UUID.randomUUID())));

        assertThatThrownBy(() -> useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .isInstanceOfSatisfying(AiResultReportException.class,
                        error -> assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_REPORT_NOT_FOUND"));
    }
}
