package com.ieltspath.learning.application.staff.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.events.learning.AiResultReportResolvedV1;
import com.ieltspath.learning.application.assessment.port.PlacementSpeakingJobStore;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.staff.exception.AiResultReportException;
import com.ieltspath.learning.application.staff.result.AiResultReportView;
import com.ieltspath.learning.application.staff.service.AiResultEvidenceDrop;
import com.ieltspath.learning.application.staff.service.AiResultReviewEffects;
import com.ieltspath.learning.application.staff.service.AiResultSubjects;
import com.ieltspath.learning.application.staff.service.ReportedResult;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.EssayRecord;
import com.ieltspath.learning.domain.gamification.repository.RewardGrantRepository;
import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.repository.AiResultReportRepository;
import com.ieltspath.learning.domain.staff.repository.StaffInsightRepository;
import com.ieltspath.learning.domain.staff.vo.AiResultReportDecision;
import com.ieltspath.learning.domain.staff.vo.AiResultReportFault;
import com.ieltspath.learning.domain.staff.vo.AiResultReportReason;
import com.ieltspath.learning.domain.staff.vo.AiResultReportStatus;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;
import com.ieltspath.learning.domain.staff.vo.StaffRecords.WorkKind;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ResolveAiResultReportUseCaseTest {
    private final LearnerLock lock = mock(LearnerLock.class);
    private final AiResultReportRepository reports = mock(AiResultReportRepository.class);
    private final AiResultSubjects subjects = mock(AiResultSubjects.class);
    private final AiResultEvidenceDrop evidenceDrop = mock(AiResultEvidenceDrop.class);
    private final AiResultReviewEffects reviewEffects = mock(AiResultReviewEffects.class);
    private final MasteryProfileUpdater profiles = mock(MasteryProfileUpdater.class);
    private final RewardGrantRepository rewards = mock(RewardGrantRepository.class);
    private final StaffInsightRepository workItems = mock(StaffInsightRepository.class);
    private final PlacementSpeakingJobStore outbox = mock(PlacementSpeakingJobStore.class);
    private final ObjectMapper json = Jackson2ObjectMapperBuilder.json().build();
    private final ResolveAiResultReportUseCase useCase = new ResolveAiResultReportUseCase(lock, reports, subjects,
            evidenceDrop, reviewEffects, profiles, rewards, workItems, outbox, json);

    private final UUID learner = UUID.randomUUID();
    private final UUID examiner = UUID.randomUUID();
    private final UUID subjectId = UUID.randomUUID();
    private final UUID ledger = UUID.randomUUID();

    private AiResultReport pending(AiResultSubjectType type, int cost, UUID ledgerEntry) {
        AiResultReport report = AiResultReport.open(UUID.randomUUID(), learner, type, subjectId,
                AiResultReportReason.WRONG_SCORE, null, cost, ledgerEntry, AiResultReportFixtures.NOW, java.time.Duration.ofHours(72));
        when(reports.findById(report.id())).thenReturn(Optional.of(report));
        when(reports.findForUpdate(report.id())).thenReturn(Optional.of(report));
        when(reports.saveResolution(report)).thenReturn(true);
        return report;
    }

    private AiResultReport pending(int cost, UUID ledgerEntry) {
        return pending(AiResultSubjectType.WRITING_SUBMISSION, cost, ledgerEntry);
    }

    private ReportedResult essayExists() {
        var prompt = AiResultReportFixtures.prompt(UUID.randomUUID(), List.of(UUID.randomUUID()));
        ReportedResult result = new ReportedResult.Writing(AiResultReportFixtures.lessonEssay(learner, prompt,
                AiResultReportFixtures.grade(UUID.randomUUID()), 3, ledger));
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.of(result));
        return result;
    }

    private AiResultReportResolvedV1 sentEvent(AiResultReport report) throws Exception {
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Instant> at = ArgumentCaptor.forClass(Instant.class);
        verify(outbox).appendOutbox(eq(ResolveAiResultReportUseCase.resolvedEventId(report.id())),
                eq(AiResultReportResolvedV1.EVENT_TYPE), payload.capture(), at.capture());
        AiResultReportResolvedV1 event = json.readValue(payload.getValue(), AiResultReportResolvedV1.class);
        assertThat(event.resolvedAt()).isEqualTo(at.getValue());
        return event;
    }

    // ---- accept: the score is wrong ---------------------------------------------------------------------------------

    @Test
    void acceptingForTheScoreTakesBackOnlyTheEvidenceRebuildsMasteryHandlesReviewsAndRefunds() {
        AiResultReport report = pending(3, ledger);
        ReportedResult reported = essayExists();
        UUID lostPoint = UUID.randomUUID();
        when(evidenceDrop.drop(learner, reported)).thenReturn(Set.of(lostPoint));

        AiResultReportView view = useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã xem lại");

        InOrder order = inOrder(lock, reports, evidenceDrop, profiles, reviewEffects, rewards, workItems, outbox);
        order.verify(lock).lock(learner);
        order.verify(reports).findForUpdate(report.id());
        order.verify(reports).saveResolution(report);
        order.verify(evidenceDrop).drop(learner, reported);
        order.verify(profiles).rebuild(learner, Set.of(lostPoint));
        order.verify(reviewEffects).apply(learner, reported, Set.of(lostPoint));
        order.verify(rewards).enqueue(ResolveAiResultReportUseCase.refundGrantId(report.id()), learner,
                "AI_GRADING_REFUND", ledger.toString(), 3);
        order.verify(workItems).completeWorkItem(WorkKind.AI_RESULT_REPORT, report.id(), examiner, "ACCEPT");
        order.verify(outbox).appendOutbox(any(), eq(AiResultReportResolvedV1.EVENT_TYPE), anyString(), any());
        assertThat(view.status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(view.fault()).isEqualTo(AiResultReportFault.SCORE);
        assertThat(view.refundedPoints()).isEqualTo(3);
        assertThat(view.resolutionNote()).isEqualTo("Đã xem lại");
    }

    @Test
    void nothingIsRefundedForAFreeGradingBeingAccepted() {
        AiResultReport report = pending(0, null);
        essayExists();

        AiResultReportView view = useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã ghi nhận");

        verify(rewards, never()).enqueue(any(), any(), anyString(), anyString(), anyInt());
        verify(rewards, never()).enqueue(any(), anyString(), anyString(), anyInt());
        assertThat(view.refundedPoints()).isZero();
        verify(workItems).completeWorkItem(WorkKind.AI_RESULT_REPORT, report.id(), examiner, "ACCEPT");
    }

    @Test
    void masteryIsNotRebuiltWhenNoEvidenceWasWritten() {
        AiResultReport report = pending(3, ledger);
        ReportedResult reported = essayExists();
        when(evidenceDrop.drop(learner, reported)).thenReturn(Set.of());

        useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT, AiResultReportFault.SCORE, "Đã ghi nhận");

        verify(profiles, never()).rebuild(any(), any());
        verify(reviewEffects).apply(learner, reported, Set.of());
    }

    @Test
    void theRefundIsStillOwedWhenTheGradedSubmissionIsGone() {
        AiResultReport report = pending(3, ledger);
        when(subjects.find(learner, AiResultSubjectType.WRITING_SUBMISSION, subjectId)).thenReturn(Optional.empty());

        useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT, AiResultReportFault.SCORE, "Đã ghi nhận");

        verifyNoInteractions(evidenceDrop, profiles, reviewEffects);
        verify(rewards).enqueue(ResolveAiResultReportUseCase.refundGrantId(report.id()), learner, "AI_GRADING_REFUND",
                ledger.toString(), 3);
    }

    // ---- accept: only the feedback is wrong -------------------------------------------------------------------------

    @Test
    void acceptingForTheFeedbackOnlyRefundsAndLeavesEvidenceMasteryAndReviewsAlone() {
        AiResultReport report = pending(3, ledger);

        AiResultReportView view = useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.FEEDBACK, "Nhận xét chưa phù hợp");

        verifyNoInteractions(subjects, evidenceDrop, profiles, reviewEffects);
        verify(rewards).enqueue(ResolveAiResultReportUseCase.refundGrantId(report.id()), learner, "AI_GRADING_REFUND",
                ledger.toString(), 3);
        verify(workItems).completeWorkItem(WorkKind.AI_RESULT_REPORT, report.id(), examiner, "ACCEPT");
        assertThat(view.status()).isEqualTo(AiResultReportStatus.ACCEPTED);
        assertThat(view.fault()).isEqualTo(AiResultReportFault.FEEDBACK);
        assertThat(view.refundedPoints()).isEqualTo(3);
    }

    @Test
    void acceptingForTheFeedbackOfAFreeGradingRefundsNothing() {
        AiResultReport report = pending(0, null);

        AiResultReportView view = useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.FEEDBACK, "Nhận xét chưa phù hợp");

        verifyNoInteractions(subjects, evidenceDrop, profiles, reviewEffects, rewards);
        assertThat(view.refundedPoints()).isZero();
    }

    @Test
    void acceptingNeedsTheFaultAndChangesNothingWithout() {
        AiResultReport report = pending(3, ledger);

        assertThatThrownBy(() -> useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT, null, "Đã xem"))
                .isInstanceOfSatisfying(AiResultReportException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(400);
                    assertThat(error.getMessage()).contains("điểm số hoặc nhận xét");
                });

        assertThat(report.isPending()).isTrue();
        verifyNoInteractions(subjects, evidenceDrop, profiles, reviewEffects, rewards, workItems, outbox);
        verify(reports, never()).saveResolution(any());
    }

    // ---- dismiss ----------------------------------------------------------------------------------------------------

    @Test
    void dismissingChangesNothingButTheReportItsWorkItemAndTheEvent() {
        AiResultReport report = pending(3, ledger);

        AiResultReportView view = useCase.execute(examiner, report.id(), AiResultReportDecision.DISMISS, null,
                "Điểm hợp lý");

        verifyNoInteractions(subjects, evidenceDrop, profiles, reviewEffects, rewards);
        verify(workItems).completeWorkItem(WorkKind.AI_RESULT_REPORT, report.id(), examiner, "DISMISS");
        assertThat(view.status()).isEqualTo(AiResultReportStatus.DISMISSED);
        assertThat(view.fault()).isNull();
        assertThat(view.refundedPoints()).isZero();
    }

    @Test
    void aFaultSentWithADismissalIsIgnored() {
        AiResultReport report = pending(3, ledger);

        AiResultReportView view = useCase.execute(examiner, report.id(), AiResultReportDecision.DISMISS,
                AiResultReportFault.SCORE, "Điểm hợp lý");

        assertThat(view.status()).isEqualTo(AiResultReportStatus.DISMISSED);
        assertThat(view.fault()).isNull();
        verifyNoInteractions(subjects, evidenceDrop, profiles, reviewEffects, rewards);
    }

    // ---- the event for the learner ----------------------------------------------------------------------------------

    @Test
    void anAcceptedScoreIsWrittenToTheOutboxInTheSameTransactionWithTheNoteAndTheRefund() throws Exception {
        AiResultReport report = pending(3, ledger);
        essayExists();

        useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT, AiResultReportFault.SCORE, "Đã xem lại");

        AiResultReportResolvedV1 event = sentEvent(report);
        assertThat(event.eventId()).isEqualTo(ResolveAiResultReportUseCase.resolvedEventId(report.id()));
        assertThat(event.reportId()).isEqualTo(report.id());
        assertThat(event.userId()).isEqualTo(learner);
        assertThat(event.subjectType()).isEqualTo("WRITING_SUBMISSION");
        assertThat(event.subjectId()).isEqualTo(subjectId);
        assertThat(event.attemptId()).isNull();
        assertThat(event.status()).isEqualTo("ACCEPTED");
        assertThat(event.fault()).isEqualTo("SCORE");
        assertThat(event.refundedPoints()).isEqualTo(3);
        assertThat(event.resolutionNote()).isEqualTo("Đã xem lại");
        assertThat(event.resolvedAt()).isEqualTo(report.resolvedAt());
    }

    @Test
    void anAcceptedFeedbackIsWrittenToTheOutboxToo() throws Exception {
        AiResultReport report = pending(3, ledger);

        useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT, AiResultReportFault.FEEDBACK, "Chưa phù hợp");

        AiResultReportResolvedV1 event = sentEvent(report);
        assertThat(event.status()).isEqualTo("ACCEPTED");
        assertThat(event.fault()).isEqualTo("FEEDBACK");
        assertThat(event.refundedPoints()).isEqualTo(3);
    }

    @Test
    void aDismissalIsWrittenToTheOutboxWithoutFaultOrRefund() throws Exception {
        AiResultReport report = pending(3, ledger);

        useCase.execute(examiner, report.id(), AiResultReportDecision.DISMISS, null, "Điểm hợp lý");

        AiResultReportResolvedV1 event = sentEvent(report);
        assertThat(event.status()).isEqualTo("DISMISSED");
        assertThat(event.fault()).isNull();
        assertThat(event.refundedPoints()).isZero();
        assertThat(event.resolutionNote()).isEqualTo("Điểm hợp lý");
    }

    @Test
    void theEventOfAnAssessmentEssayCarriesItsAttemptEvenWhenOnlyTheFeedbackIsWrong() throws Exception {
        AiResultReport report = pending(AiResultSubjectType.ASSESSMENT_ESSAY, 0, null);
        UUID attempt = UUID.randomUUID();
        var record = new EssayRecord(attempt, UUID.randomUUID(), "Stem", "GRADED", "{}");
        when(subjects.find(learner, AiResultSubjectType.ASSESSMENT_ESSAY, subjectId))
                .thenReturn(Optional.of(new ReportedResult.AssessmentEssay(record, null)));

        useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT, AiResultReportFault.FEEDBACK, "Chưa phù hợp");

        assertThat(sentEvent(report).attemptId()).isEqualTo(attempt);
        verifyNoInteractions(evidenceDrop, profiles, reviewEffects);
    }

    @Test
    void theEventOfADismissedAssessmentEssayCarriesItsAttemptAndTheEventOfAnEssayThatIsGoneHasNone() throws Exception {
        AiResultReport dismissed = pending(AiResultSubjectType.ASSESSMENT_ESSAY, 0, null);
        UUID attempt = UUID.randomUUID();
        when(subjects.find(learner, AiResultSubjectType.ASSESSMENT_ESSAY, subjectId)).thenReturn(Optional.of(
                new ReportedResult.AssessmentEssay(new EssayRecord(attempt, UUID.randomUUID(), "Stem", "GRADED", "{}"),
                        null)));

        useCase.execute(examiner, dismissed.id(), AiResultReportDecision.DISMISS, null, "Điểm hợp lý");

        assertThat(sentEvent(dismissed).attemptId()).isEqualTo(attempt);

        UUID otherSubject = UUID.randomUUID();
        AiResultReport gone = AiResultReport.open(UUID.randomUUID(), learner, AiResultSubjectType.ASSESSMENT_ESSAY,
                otherSubject, AiResultReportReason.OFFENSIVE, null, 0, null, AiResultReportFixtures.NOW, java.time.Duration.ofHours(72));
        when(reports.findById(gone.id())).thenReturn(Optional.of(gone));
        when(reports.findForUpdate(gone.id())).thenReturn(Optional.of(gone));
        when(reports.saveResolution(gone)).thenReturn(true);
        when(subjects.find(learner, AiResultSubjectType.ASSESSMENT_ESSAY, otherSubject)).thenReturn(Optional.empty());

        useCase.execute(examiner, gone.id(), AiResultReportDecision.DISMISS, null, "Không đổi");

        assertThat(sentEvent(gone).attemptId()).isNull();
    }

    // ---- refusals ---------------------------------------------------------------------------------------------------

    @Test
    void aReportAlreadyDecidedIsAConflictThatChangesAndSendsNothing() {
        AiResultReport report = pending(3, ledger);
        report.dismiss(examiner, "Đã xử lý", AiResultReportFixtures.NOW);

        assertThatThrownBy(() -> useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đổi ý")).isInstanceOfSatisfying(AiResultReportException.class, error -> {
            assertThat(error.getStatus()).isEqualTo(409);
            assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_REPORT_RESOLVED");
        });
        verify(reports, never()).saveResolution(any());
        verifyNoInteractions(subjects, evidenceDrop, profiles, reviewEffects, rewards, workItems, outbox);
    }

    @Test
    void aDecisionLostToAConcurrentRequestIsAlsoAConflictAndSendsNothing() {
        AiResultReport report = pending(3, ledger);
        when(reports.saveResolution(report)).thenReturn(false);
        essayExists();

        assertThatThrownBy(() -> useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã xem")).isInstanceOfSatisfying(AiResultReportException.class,
                error -> assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_REPORT_RESOLVED"));
        verifyNoInteractions(evidenceDrop, profiles, reviewEffects, rewards, workItems, outbox);
    }

    @Test
    void anUnknownReportIsNotFound() {
        UUID missing = UUID.randomUUID();
        when(reports.findById(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(examiner, missing, AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, "Đã xem")).isInstanceOfSatisfying(AiResultReportException.class, error -> {
            assertThat(error.getStatus()).isEqualTo(404);
            assertThat(error.getDetails()).containsEntry("code", "AI_RESULT_REPORT_NOT_FOUND");
        });
        verifyNoInteractions(lock, outbox);
    }

    @Test
    void aDecisionWithoutANoteIsRefusedBeforeAnythingChanges() {
        AiResultReport report = pending(3, ledger);

        assertThatThrownBy(() -> useCase.execute(examiner, report.id(), AiResultReportDecision.ACCEPT,
                AiResultReportFault.SCORE, " ")).isInstanceOfSatisfying(AiResultReportException.class,
                error -> assertThat(error.getStatus()).isEqualTo(400));
        assertThat(report.isPending()).isTrue();
        verifyNoInteractions(subjects, evidenceDrop, profiles, reviewEffects, rewards, workItems, outbox);
    }

    @Test
    void theRefundGrantIdAndTheEventIdAreStableForTheSameReportAndDifferBetweenReports() {
        UUID report = UUID.randomUUID();

        assertThat(ResolveAiResultReportUseCase.refundGrantId(report))
                .isEqualTo(ResolveAiResultReportUseCase.refundGrantId(report))
                .isNotEqualTo(ResolveAiResultReportUseCase.refundGrantId(UUID.randomUUID()));
        assertThat(ResolveAiResultReportUseCase.refundGrantId(report).version()).isEqualTo(5);
        assertThat(ResolveAiResultReportUseCase.resolvedEventId(report))
                .isEqualTo(ResolveAiResultReportUseCase.resolvedEventId(report))
                .isNotEqualTo(ResolveAiResultReportUseCase.refundGrantId(report));
    }
}
