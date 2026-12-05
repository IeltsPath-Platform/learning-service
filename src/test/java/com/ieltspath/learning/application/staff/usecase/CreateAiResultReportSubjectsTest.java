package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.assessment.result.TestEssayGrade;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.service.AiResultReportSettings;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.service.ReportedResult;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.EssayRecord;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.Queue;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Every kind of AI result can be reported once graded, and nothing can be reported before or without it. */
class CreateAiResultReportSubjectsTest {
    private static final Instant NOW = AiResultReportFixtures.NOW;

    private final AiResultSubjects subjects = mock(AiResultSubjects.class);
    private final AiResultReportRepository reports = mock(AiResultReportRepository.class);
    private final StaffInsightRepository workItems = mock(StaffInsightRepository.class);
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
    private final com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore OUTBOX =
            mock(com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore.class);
    private final CreateAiResultReportUseCase useCase = new CreateAiResultReportUseCase(mock(LearnerLock.class), subjects,
            reports, workItems, OUTBOX, JSON, new AiResultReportSettings(5, 30, 72), Clock.fixed(NOW, ZoneOffset.UTC));
    private final UUID learner = UUID.randomUUID();
    private final UUID subjectId = UUID.randomUUID();
    private final EssayPrompt prompt = AiResultReportFixtures.prompt(UUID.randomUUID(), List.of(UUID.randomUUID()));

    private void found(AiResultSubjectType type, ReportedResult result) {
        when(subjects.find(learner, type, subjectId)).thenReturn(Optional.of(result));
        when(reports.insert(any())).thenReturn(true);
    }

    private void reportedWithOneWorkItem(AiResultSubjectType type) {
        var view = useCase.execute(learner, type, subjectId, AiResultReportReason.WRONG_SCORE, null);

        assertThat(view.status()).isEqualTo(AiResultReportStatus.PENDING);
        assertThat(view.subjectType()).isEqualTo(type);
        assertThat(view.subjectId()).isEqualTo(subjectId);
        verify(workItems).addWorkItem(eq(Queue.EXAMINER), eq(WorkKind.AI_RESULT_REPORT), eq(learner), eq(view.id()),
                anyString());
        ArgumentCaptor<AiResultReport> stored = ArgumentCaptor.forClass(AiResultReport.class);
        verify(reports).insert(stored.capture());
        assertThat(stored.getValue().subjectType()).isEqualTo(type);
    }

    private AiResultReportException refused(AiResultSubjectType type) {
        return org.junit.jupiter.api.Assertions.assertThrows(AiResultReportException.class, () -> useCase.execute(learner,
                type, subjectId, AiResultReportReason.WRONG_SCORE, null));
    }

    private WritingSubmission recent(WritingSubmission essay) {
        return essay.gradedAt(NOW.minus(Duration.ofHours(2)));
    }

    // C1 to C5

    @Test
    void aGradedFreeWritingCanBeReportedAndAddsOneExaminerWorkItem() {
        found(AiResultSubjectType.WRITING_SUBMISSION, new ReportedResult.Writing(recent(AiResultReportFixtures.freeEssay(
                learner, prompt, AiResultReportFixtures.grade(), 3, UUID.randomUUID()))));

        reportedWithOneWorkItem(AiResultSubjectType.WRITING_SUBMISSION);
    }

    @Test
    void aGradedFreeSpeakingCanBeReported() {
        var submission = AiResultReportFixtures.speaking(learner, null, SpeakingSubmissionStatus.GRADED, 5,
                UUID.randomUUID(), UUID.randomUUID());
        when(submission.gradedAt()).thenReturn(NOW.minus(Duration.ofHours(2)));
        found(AiResultSubjectType.SPEAKING_SUBMISSION, new ReportedResult.Speaking(submission));

        reportedWithOneWorkItem(AiResultSubjectType.SPEAKING_SUBMISSION);
    }

    @Test
    void aGradedPracticeEssayCanBeReported() {
        found(AiResultSubjectType.WRITING_SUBMISSION, new ReportedResult.Writing(recent(
                AiResultReportFixtures.practiceEssay(learner, UUID.randomUUID(), prompt,
                        AiResultReportFixtures.grade(UUID.randomUUID()), 3, UUID.randomUUID()))));

        reportedWithOneWorkItem(AiResultSubjectType.WRITING_SUBMISSION);
    }

    @Test
    void aGradedPracticeSpeakingCanBeReported() {
        var submission = AiResultReportFixtures.speaking(learner, UUID.randomUUID(), SpeakingSubmissionStatus.GRADED, 5,
                UUID.randomUUID(), UUID.randomUUID());
        when(submission.gradedAt()).thenReturn(NOW.minus(Duration.ofHours(2)));
        found(AiResultSubjectType.SPEAKING_SUBMISSION, new ReportedResult.Speaking(submission));

        reportedWithOneWorkItem(AiResultSubjectType.SPEAKING_SUBMISSION);
    }

    @Test
    void anAssessmentEssayWhoseGradingJobIsDoneCanBeReported() {
        var record = new EssayRecord(UUID.randomUUID(), UUID.randomUUID(), "Stem", "GRADED", "{}",
                NOW.minus(Duration.ofHours(2)));
        var grade = new TestEssayGrade(subjectId, "TASK_2", 200, false, "Text", AiResultReportFixtures.grade(
                UUID.randomUUID()), null);
        found(AiResultSubjectType.ASSESSMENT_ESSAY, new ReportedResult.AssessmentEssay(record, grade));

        reportedWithOneWorkItem(AiResultSubjectType.ASSESSMENT_ESSAY);
    }

    // C6, C7

    @Test
    void aResultOfAnotherLearnerIsNotFoundBecauseTheLookupIsByOwner() {
        UUID other = UUID.randomUUID();
        when(subjects.find(other, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.of(
                new ReportedResult.Writing(recent(AiResultReportFixtures.freeEssay(other, prompt,
                        AiResultReportFixtures.grade(), 3, UUID.randomUUID())))));
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.empty());

        AiResultReportException error = refused(AiResultSubjectType.WRITING_SUBMISSION);

        assertThat(error.getStatus()).isEqualTo(404);
        assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_NOT_FOUND");
        verify(subjects).find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId);
        verify(reports, never()).insert(any());
    }

    @Test
    void anUnknownSubjectIdIsNotFoundForEveryKindOfResult() {
        for (AiResultSubjectType type : AiResultSubjectType.values()) {
            when(subjects.find(learner, type, subjectId)).thenReturn(Optional.empty());

            AiResultReportException error = refused(type);

            assertThat(error.getStatus()).isEqualTo(404);
            assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_NOT_FOUND");
        }
        verify(reports, never()).insert(any());
    }

    // C8: not graded yet

    @Test
    void anEssayStillBeingGradedOrWaitingForPaymentOrFailedIsNotReportable() {
        WritingSubmission grading = WritingSubmission.start(UUID.randomUUID(), learner, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "essay", 260, prompt, 3, NOW);
        WritingSubmission paymentPending = WritingSubmission.start(UUID.randomUUID(), learner, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "essay", 260, prompt, 3, NOW);
        paymentPending.recordGrade(AiResultReportFixtures.grade(UUID.randomUUID()));
        WritingSubmission failed = WritingSubmission.start(UUID.randomUUID(), learner, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "essay", 260, prompt, 3, NOW);
        failed.fail("LLM_UNAVAILABLE");

        for (WritingSubmission essay : List.of(grading, paymentPending, failed)) {
            when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                    .thenReturn(Optional.of(new ReportedResult.Writing(essay)));

            AiResultReportException error = refused(AiResultSubjectType.WRITING_SUBMISSION);

            assertThat(error.getStatus()).isEqualTo(409);
            assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_NOT_REPORTABLE");
        }
        verify(reports, never()).insert(any());
    }

    @ParameterizedTest
    @EnumSource(value = SpeakingSubmissionStatus.class, mode = EnumSource.Mode.EXCLUDE, names = {"GRADED"})
    void aSpeakingSubmissionInAnyStatusButGradedIsNotReportable(SpeakingSubmissionStatus status) {
        var submission = AiResultReportFixtures.speaking(learner, null, status, 5, null, UUID.randomUUID());
        when(subjects.find(learner, AiResultSubjectType.SPEAKING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(new ReportedResult.Speaking(submission)));

        AiResultReportException error = refused(AiResultSubjectType.SPEAKING_SUBMISSION);

        assertThat(error.getStatus()).isEqualTo(409);
        assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_NOT_REPORTABLE");
        verify(reports, never()).insert(any());
    }

    @Test
    void anAssessmentEssayWithNoGradeYetOrAFailedJobIsNotReportable() {
        var pending = new EssayRecord(UUID.randomUUID(), UUID.randomUUID(), "Stem", "PROCESSING", null);
        var failed = new EssayRecord(UUID.randomUUID(), UUID.randomUUID(), "Stem", "FAILED", "{}", NOW);
        var ungraded = new TestEssayGrade(subjectId, "TASK_2", 200, null, "Text", null, "NOT_CONFIGURED");
        for (var result : List.of(new ReportedResult.AssessmentEssay(pending, null),
                new ReportedResult.AssessmentEssay(failed, ungraded))) {
            when(subjects.find(learner, AiResultSubjectType.ASSESSMENT_ESSAY, subjectId)).thenReturn(Optional.of(result));

            assertThat(refused(AiResultSubjectType.ASSESSMENT_ESSAY).getDetails())
                    .containsEntry("code", "AI_RESULT_NOT_REPORTABLE");
        }
    }

    // C9: graded by an examiner

    @Test
    void anEssayOrASpeakingSubmissionSentToAnExaminerIsNotReportable() {
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.of(
                new ReportedResult.Writing(AiResultReportFixtures.essayForExaminer(learner, prompt))));
        var forExaminer = AiResultReportFixtures.speaking(learner, null, SpeakingSubmissionStatus.NEEDS_EXAMINER, 5, null,
                UUID.randomUUID());
        when(subjects.find(learner, AiResultSubjectType.SPEAKING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(new ReportedResult.Speaking(forExaminer)));

        assertThat(refused(AiResultSubjectType.WRITING_SUBMISSION).getDetails())
                .containsEntry("code", "AI_RESULT_NOT_REPORTABLE");
        assertThat(refused(AiResultSubjectType.SPEAKING_SUBMISSION).getDetails())
                .containsEntry("code", "AI_RESULT_NOT_REPORTABLE");
        verify(reports, never()).insert(any());
    }
}
