package com.ieltspath.learning.application.staff.usecase;

import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportView;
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
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CreateAiResultReportUseCaseTest {
    private static final Instant NOW = AiResultReportFixtures.NOW;

    private final LearnerLock lock = mock(LearnerLock.class);
    private final AiResultSubjects subjects = mock(AiResultSubjects.class);
    private final AiResultReportRepository reports = mock(AiResultReportRepository.class);
    private final StaffInsightRepository workItems = mock(StaffInsightRepository.class);
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
    private final com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore outbox =
            mock(com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore.class);
    private final CreateAiResultReportUseCase useCase = new CreateAiResultReportUseCase(lock, subjects, reports,
            workItems, outbox, JSON, new AiResultReportSettings(5, 30, 72), Clock.fixed(NOW, ZoneOffset.UTC));

    private final UUID learner = UUID.randomUUID();
    private final UUID subjectId = UUID.randomUUID();
    private final UUID ledger = UUID.randomUUID();

    private WritingSubmission gradedEssay(int cost, UUID ledgerEntry, Instant gradedAt) {
        var prompt = AiResultReportFixtures.prompt(UUID.randomUUID(), List.of(UUID.randomUUID()));
        return AiResultReportFixtures.lessonEssay(learner, prompt, AiResultReportFixtures.grade(UUID.randomUUID()),
                cost, ledgerEntry).gradedAt(gradedAt);
    }

    private ReportedResult gradedEssay(int cost, UUID ledgerEntry) {
        return new ReportedResult.Writing(gradedEssay(cost, ledgerEntry, NOW.minus(Duration.ofHours(1))));
    }

    private void found(ReportedResult result) {
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.of(result));
        when(reports.insert(any())).thenReturn(true);
    }

    private AiResultReport existingReport(UUID id, AiResultReportReason reason) {
        return AiResultReport.restore(id, learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId, reason, null,
                AiResultReportStatus.PENDING, null, null, null, null, 3, ledger, 0, NOW, java.time.Instant.parse("2099-01-01T00:00:00Z"));
    }

    private AiResultReportException refusedWith(AiResultReportReason reason, String note) {
        return org.junit.jupiter.api.Assertions.assertThrows(AiResultReportException.class, () -> useCase.execute(learner,
                AiResultSubjectType.WRITING_SUBMISSION, subjectId, reason, note));
    }

    @Test
    void reportsAGradedResultUnderTheLearnersLockAndQueuesWorkForExaminers() {
        found(gradedEssay(3, ledger));

        AiResultReportView view = useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, "Band quá thấp");

        InOrder order = inOrder(lock, subjects, reports, workItems);
        order.verify(lock).lock(learner);
        order.verify(subjects).find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId);
        ArgumentCaptor<AiResultReport> stored = ArgumentCaptor.forClass(AiResultReport.class);
        order.verify(reports).insert(stored.capture());
        order.verify(workItems).addWorkItem(eq(Queue.EXAMINER), eq(WorkKind.AI_RESULT_REPORT), eq(learner),
                eq(stored.getValue().id()), anyString());
        assertThat(stored.getValue().userId()).isEqualTo(learner);
        assertThat(stored.getValue().pointCost()).isEqualTo(3);
        assertThat(stored.getValue().debitLedgerEntryId()).isEqualTo(ledger);
        assertThat(stored.getValue().createdAt()).isEqualTo(NOW);
        assertThat(view.id()).isEqualTo(stored.getValue().id());
        assertThat(view.status()).isEqualTo(AiResultReportStatus.PENDING);
        assertThat(view.fault()).isNull();
        assertThat(view.refundedPoints()).isZero();
        assertThat(view.note()).isEqualTo("Band quá thấp");
    }

    @Test
    void theReportIsDueAfterTheConfiguredHoursAndIsWrittenToTheOutboxForTheExaminers() throws Exception {
        found(gradedEssay(3, ledger));

        AiResultReportView view = useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, "Ghi chú riêng của học viên");

        assertThat(view.dueAt()).isEqualTo(NOW.plus(Duration.ofHours(72)));
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        UUID eventId = CreateAiResultReportUseCase.createdEventId(view.id());
        verify(outbox).appendOutbox(eq(eventId), eq("AiResultReportCreated.v1"), payload.capture(), eq(NOW));
        var event = JSON.readTree(payload.getValue());
        assertThat(event.get("reportId").asText()).isEqualTo(view.id().toString());
        assertThat(event.get("userId").asText()).isEqualTo(learner.toString());
        assertThat(event.get("subjectType").asText()).isEqualTo("WRITING_SUBMISSION");
        assertThat(event.get("reason").asText()).isEqualTo("WRONG_SCORE");
        assertThat(Instant.parse(event.get("dueAt").asText())).isEqualTo(view.dueAt());
        assertThat(payload.getValue()).doesNotContain("Ghi chú riêng");
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(workItems).addWorkItem(any(), any(), any(), any(), detail.capture());
        assertThat(JSON.readTree(detail.getValue()).get("dueAt").asText()).isEqualTo(view.dueAt().toString());
        assertThat(CreateAiResultReportUseCase.createdEventId(view.id())).isEqualTo(eventId);
    }

    @Test
    void aRefusedReportWritesNoEvent() {
        found(gradedEssay(3, ledger));
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(existingReport(UUID.randomUUID(), AiResultReportReason.WRONG_SCORE)));

        refusedWith(AiResultReportReason.WRONG_SCORE, null);

        verify(outbox, never()).appendOutbox(any(), any(), any(), any());
    }

    @Test
    void theWorkItemNamesTheKindOfResultAndTheReason() {
        found(gradedEssay(0, null));

        useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId, AiResultReportReason.OFFENSIVE, null);

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(workItems).addWorkItem(any(), any(), any(), any(), detail.capture());
        assertThat(detail.getValue()).contains("\"subjectType\":\"WRITING_SUBMISSION\"")
                .contains("\"reason\":\"OFFENSIVE\"");
    }

    @Test
    void aResultThatIsNotTheLearnersOrDoesNotExistIsNotFound() {
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.empty());

        AiResultReportException error = refusedWith(AiResultReportReason.WRONG_SCORE, null);

        assertThat(error.getStatus()).isEqualTo(404);
        assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_NOT_FOUND");
        assertThat(error.getMessage()).contains("Không tìm thấy");
        verify(reports, never()).insert(any());
        verifyNoInteractions(workItems);
    }

    @Test
    void aResultNotGradedByTheAiYetCannotBeReported() {
        var prompt = AiResultReportFixtures.prompt(UUID.randomUUID(), List.of());
        found(new ReportedResult.Writing(AiResultReportFixtures.essayForExaminer(learner, prompt)));

        AiResultReportException error = refusedWith(AiResultReportReason.WRONG_SCORE, null);

        assertThat(error.getStatus()).isEqualTo(409);
        assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_NOT_REPORTABLE");
        verify(reports, never()).insert(any());
    }

    @Test
    void aSpeakingSubmissionStillBeingGradedCannotBeReported() {
        var submission = AiResultReportFixtures.speaking(learner, null, SpeakingSubmissionStatus.GRADING, 5, null,
                UUID.randomUUID());
        when(subjects.find(learner, AiResultSubjectType.SPEAKING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(new ReportedResult.Speaking(submission)));

        assertThatThrownBy(() -> useCase.execute(learner, AiResultSubjectType.SPEAKING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, null)).isInstanceOfSatisfying(AiResultReportException.class,
                error -> assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_NOT_REPORTABLE"));
    }

    @Test
    void anAssessmentEssayWithoutAGradeCannotBeReported() {
        UUID attempt = UUID.randomUUID();
        var essay = new EssayRecord(attempt, UUID.randomUUID(), "Stem", "FAILED", null);
        when(subjects.find(learner, AiResultSubjectType.ASSESSMENT_ESSAY, subjectId))
                .thenReturn(Optional.of(new ReportedResult.AssessmentEssay(essay, null)));

        assertThatThrownBy(() -> useCase.execute(learner, AiResultSubjectType.ASSESSMENT_ESSAY, subjectId,
                AiResultReportReason.WRONG_SCORE, null)).isInstanceOfSatisfying(AiResultReportException.class,
                error -> assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_NOT_REPORTABLE"));
    }

    @Test
    void aSecondReportOfTheSameResultNamesTheFirst() {
        found(gradedEssay(3, ledger));
        UUID existing = UUID.randomUUID();
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(existingReport(existing, AiResultReportReason.WRONG_SCORE)));

        AiResultReportException error = refusedWith(AiResultReportReason.WRONG_SCORE, null);

        assertThat(error.getStatus()).isEqualTo(409);
        assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_ALREADY_REPORTED")
                .containsEntry("reportId", existing.toString());
        verify(reports, never()).insert(any());
        verifyNoInteractions(workItems);
    }

    @Test
    void aReportInsertedByAConcurrentRequestIsTheSameConflict() {
        found(gradedEssay(3, ledger));
        UUID winner = UUID.randomUUID();
        when(reports.insert(any())).thenReturn(false);
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.empty())
                .thenReturn(Optional.of(existingReport(winner, AiResultReportReason.OFFENSIVE)));

        assertThat(refusedWith(AiResultReportReason.WRONG_SCORE, null).getDetails())
                .containsEntry("reportId", winner.toString());
        verifyNoInteractions(workItems);
    }

    @Test
    void theReasonOtherNeedsANote() {
        found(gradedEssay(3, ledger));

        AiResultReportException error = refusedWith(AiResultReportReason.OTHER, "  ");

        assertThat(error.getStatus()).isEqualTo(400);
        assertThat(error.getMessage()).contains("ghi chú");
        verify(reports, never()).insert(any());
    }

    // ---- limits --------------------------------------------------------------------------------------------------

    @Test
    void aLearnerWhoSentTheDailyLimitInThePast24HoursCannotReportAgain() {
        found(gradedEssay(3, ledger));
        when(reports.countSentSince(eq(learner), any())).thenReturn(5L);

        AiResultReportException error = refusedWith(AiResultReportReason.WRONG_SCORE, null);

        assertThat(error.getStatus()).isEqualTo(429);
        assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_REPORT_LIMIT");
        assertThat(error.getMessage()).isEqualTo("Bạn đã gửi 5 báo cáo trong 24 giờ qua. Hãy thử lại sau.");
        verify(reports, never()).insert(any());
        verifyNoInteractions(workItems);
    }

    @Test
    void theLimitIsReachedAtTheFifthReportNotBeforeAndCountsEveryStatus() {
        found(gradedEssay(3, ledger));
        when(reports.countSentSince(eq(learner), any())).thenReturn(4L);

        assertThat(useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, null).status()).isEqualTo(AiResultReportStatus.PENDING);
    }

    @Test
    void theWindowIsTheRollingLast24HoursUnderTheLearnersLock() {
        found(gradedEssay(3, ledger));

        useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId, AiResultReportReason.WRONG_SCORE, null);

        InOrder order = inOrder(lock, reports);
        order.verify(lock).lock(learner);
        order.verify(reports).countSentSince(learner, NOW.minus(Duration.ofHours(24)));
        order.verify(reports).insert(any());
    }

    @Test
    void theConfiguredLimitIsTheOneInTheMessage() {
        var strict = new CreateAiResultReportUseCase(lock, subjects, reports, workItems, outbox, JSON,
                new AiResultReportSettings(2, 7, 72), Clock.fixed(NOW, ZoneOffset.UTC));
        found(gradedEssay(3, ledger));
        when(reports.countSentSince(eq(learner), any())).thenReturn(2L);

        assertThatThrownBy(() -> strict.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, null)).isInstanceOfSatisfying(AiResultReportException.class,
                error -> assertThat(error.getMessage()).isEqualTo("Bạn đã gửi 2 báo cáo trong 24 giờ qua. Hãy thử lại sau."));
    }

    @Test
    void aResultGradedMoreThanTheMaximumAgeAgoIsTooOld() {
        found(new ReportedResult.Writing(gradedEssay(3, ledger, NOW.minus(Duration.ofDays(30)).minusSeconds(1))));

        AiResultReportException error = refusedWith(AiResultReportReason.WRONG_SCORE, null);

        assertThat(error.getStatus()).isEqualTo(409);
        assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_TOO_OLD");
        assertThat(error.getMessage()).isEqualTo("Chỉ báo cáo được kết quả chấm trong 30 ngày gần đây.");
        verify(reports, never()).insert(any());
    }

    @Test
    void aResultGradedExactlyTheMaximumAgeAgoCanStillBeReported() {
        found(new ReportedResult.Writing(gradedEssay(3, ledger, NOW.minus(Duration.ofDays(30)))));

        assertThat(useCase.execute(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId,
                AiResultReportReason.WRONG_SCORE, null).status()).isEqualTo(AiResultReportStatus.PENDING);
    }

    @Test
    void theAgeOfAnAssessmentEssayIsTheTimeItsGradingJobFinished() {
        var old = new EssayRecord(UUID.randomUUID(), UUID.randomUUID(), "Stem", "GRADED", "{}",
                NOW.minus(Duration.ofDays(31)));
        var grade = new com.ieltspath.learning.application.assessment.result.TestEssayGrade(subjectId, "TASK_2", 200, false, "Text",
                AiResultReportFixtures.grade(UUID.randomUUID()), null);
        when(subjects.find(learner, AiResultSubjectType.ASSESSMENT_ESSAY, subjectId))
                .thenReturn(Optional.of(new ReportedResult.AssessmentEssay(old, grade)));

        assertThatThrownBy(() -> useCase.execute(learner, AiResultSubjectType.ASSESSMENT_ESSAY, subjectId,
                AiResultReportReason.WRONG_SCORE, null)).isInstanceOfSatisfying(AiResultReportException.class,
                error -> assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_TOO_OLD"));
    }

    @Test
    void theChecksRunInTheOrderNotReportableThenTooOldThenAlreadyReportedThenLimit() {
        // A result that is too old, already reported and over the limit says it is too old.
        found(new ReportedResult.Writing(gradedEssay(3, ledger, NOW.minus(Duration.ofDays(40)))));
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId))
                .thenReturn(Optional.of(existingReport(UUID.randomUUID(), AiResultReportReason.WRONG_SCORE)));
        when(reports.countSentSince(eq(learner), any())).thenReturn(9L);
        assertThat(refusedWith(AiResultReportReason.WRONG_SCORE, null).getDetails())
                .containsEntry("code", "AI_RESULT_TOO_OLD");

        // A recent result already reported and over the limit says it is already reported.
        found(gradedEssay(3, ledger));
        assertThat(refusedWith(AiResultReportReason.WRONG_SCORE, null).getDetails())
                .containsEntry("code", "AI_RESULT_ALREADY_REPORTED");

        // Not yet reported but over the limit says the limit.
        when(reports.findBySubject(AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.empty());
        assertThat(refusedWith(AiResultReportReason.WRONG_SCORE, null).getDetails())
                .containsEntry("code", "AI_RESULT_REPORT_LIMIT");

        // Not reportable beats everything, even a result that is also too old.
        var prompt = AiResultReportFixtures.prompt(UUID.randomUUID(), List.of());
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.of(
                new ReportedResult.Writing(AiResultReportFixtures.essayForExaminer(learner, prompt))));
        assertThat(refusedWith(AiResultReportReason.WRONG_SCORE, null).getDetails())
                .containsEntry("code", "AI_RESULT_NOT_REPORTABLE");
        verify(reports, never()).insert(any());
    }

    @Test
    void theCountIsOnlyAskedAfterTheResultPassedEveryOtherCheck() {
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.empty());

        refusedWith(AiResultReportReason.WRONG_SCORE, null);

        verify(reports, never()).countSentSince(any(), any());
    }
}
