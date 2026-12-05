package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportDetail;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.service.ReportedResult;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.EssayRecord;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What an examiner reads to decide a report: the learner's text or transcript and the AI result as stored. */
class GetAiResultReportDetailUseCaseTest {
    private final AiResultReportRepository reports = mock(AiResultReportRepository.class);
    private final AiResultSubjects subjects = mock(AiResultSubjects.class);
    private final GetAiResultReportDetailUseCase useCase = new GetAiResultReportDetailUseCase(reports, subjects);
    private final UUID learner = UUID.randomUUID();
    private final UUID subjectId = UUID.randomUUID();

    private AiResultReport reportOf(AiResultSubjectType type) {
        AiResultReport report = AiResultReport.open(UUID.randomUUID(), learner, type, subjectId,
                AiResultReportReason.WRONG_SCORE, null, 0, null, Instant.parse("2026-12-02T08:00:00Z"), java.time.Duration.ofHours(72));
        when(reports.findById(report.id())).thenReturn(Optional.of(report));
        return report;
    }

    @Test
    void anEssayReportShowsTheLearnerTheQuestionTheEssayAndTheStoredGrade() {
        AiResultReport report = reportOf(AiResultSubjectType.WRITING_SUBMISSION);
        var essay = AiResultReportFixtures.lessonEssay(learner, AiResultReportFixtures.prompt(UUID.randomUUID(),
                List.of(UUID.randomUUID())), AiResultReportFixtures.grade(UUID.randomUUID()), 3, UUID.randomUUID());
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(new ReportedResult.Writing(essay)));

        AiResultReportDetail detail = useCase.execute(report.id());

        assertThat(detail.learnerId()).isEqualTo(learner);
        assertThat(detail.report().id()).isEqualTo(report.id());
        assertThat(detail.question()).isEqualTo("Some people think... Discuss.");
        assertThat(detail.text()).isEqualTo("My essay");
        assertThat(detail.overallBand()).isEqualByComparingTo("5.0");
        assertThat(detail.result()).isInstanceOfSatisfying(WritingGrade.class, grade -> {
            assertThat(grade.overallBand()).isEqualByComparingTo("5.0");
            assertThat(grade.summary()).isEqualTo("Tóm tắt");
            assertThat(grade.criteria()).hasSize(1);
        });
    }

    @Test
    void aSpeakingReportShowsTheTranscriptAndTheStoredResult() {
        AiResultReport report = reportOf(AiResultSubjectType.SPEAKING_SUBMISSION);
        var submission = AiResultReportFixtures.speaking(learner, null, SpeakingSubmissionStatus.GRADED, 5,
                UUID.randomUUID(), UUID.randomUUID());
        when(subjects.find(learner, AiResultSubjectType.SPEAKING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(new ReportedResult.Speaking(submission)));

        AiResultReportDetail detail = useCase.execute(report.id());

        assertThat(detail.text()).isEqualTo("[Part 1 - Q1] Do you work?\nI work as a nurse.");
        assertThat(detail.overallBand()).isEqualByComparingTo("6.0");
        assertThat(detail.result()).isInstanceOfSatisfying(Map.class, shown ->
                assertThat(shown.get("overallBand")).isEqualTo("6.0"));
        assertThat(detail.question()).isNull();
    }

    @Test
    void anAssessmentEssayReportShowsTheStemTheEssayAndItsGrade() {
        AiResultReport report = reportOf(AiResultSubjectType.ASSESSMENT_ESSAY);
        var record = new EssayRecord(UUID.randomUUID(), UUID.randomUUID(), "Describe the chart.", "GRADED", "{}",
                Instant.parse("2026-12-02T07:00:00Z"));
        var grade = new TestEssayGrade(subjectId, "TASK_1", 180, false, "The chart shows...",
                AiResultReportFixtures.grade(UUID.randomUUID()), null);
        when(subjects.find(learner, AiResultSubjectType.ASSESSMENT_ESSAY, subjectId))
                .thenReturn(Optional.of(new ReportedResult.AssessmentEssay(record, grade)));

        AiResultReportDetail detail = useCase.execute(report.id());

        assertThat(detail.question()).isEqualTo("Describe the chart.");
        assertThat(detail.text()).isEqualTo("The chart shows...");
        assertThat(detail.overallBand()).isEqualByComparingTo(new BigDecimal("5.0"));
        assertThat(detail.result()).isInstanceOf(WritingGrade.class);
    }

    @Test
    void whenTheGradedSubmissionIsGoneOnlyTheReportAndTheLearnerAreReturned() {
        AiResultReport report = reportOf(AiResultSubjectType.SPEAKING_SUBMISSION);
        when(subjects.find(learner, AiResultSubjectType.SPEAKING_SUBMISSION, subjectId)).thenReturn(Optional.empty());

        AiResultReportDetail detail = useCase.execute(report.id());

        assertThat(detail.report().id()).isEqualTo(report.id());
        assertThat(detail.learnerId()).isEqualTo(learner);
        assertThat(detail.text()).isNull();
        assertThat(detail.overallBand()).isNull();
        assertThat(detail.result()).isNull();
    }

    @Test
    void anUnknownReportIsNotFound() {
        UUID missing = UUID.randomUUID();
        when(reports.findById(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(missing)).isInstanceOfSatisfying(AiResultReportException.class, error -> {
            assertThat(error.getStatus()).isEqualTo(404);
            assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_REPORT_NOT_FOUND");
        });
    }
}
