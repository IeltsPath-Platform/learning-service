package com.ieltspath.learning.application.staff.service;

import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.EssayRecord;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup.EvidenceKey;
import com.ieltspath.learning.application.service.AiResultReportFixtures;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup;
import com.ieltspath.learning.application.writing.service.InMemoryCountedPrompts;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository.StoredEvidence;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.vo.EvidenceSource;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingSubmissionStatus;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.ieltspath.learning.application.mastery.service.LessonEvidenceReference;

/** Each kind of result takes back its own evidence references and no others. */
class AiResultEvidenceDropTest {
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final SpeakingSubmissionRepository speaking = mock(SpeakingSubmissionRepository.class);
    private final AssessmentEssayLookup assessmentEssays = mock(AssessmentEssayLookup.class);
    private final InMemoryCountedPrompts counted = new InMemoryCountedPrompts();
    private final AiResultEvidenceDrop drop = new AiResultEvidenceDrop(evidence, attempts, speaking, assessmentEssays,
            InMemoryCountedPrompts.countingOver(counted));

    private final UUID learner = UUID.randomUUID();
    private final UUID question = UUID.randomUUID();
    private final UUID questionId = UUID.randomUUID();
    private final UUID taskPoint = UUID.randomUUID();
    private final UUID criterionPoint = UUID.randomUUID();
    private final EssayPrompt prompt = AiResultReportFixtures.prompt(question, List.of(taskPoint));

    @SuppressWarnings("unchecked")
    private Collection<UUID> removedReferences(Set<EvidenceSource> sources) {
        ArgumentCaptor<Collection<UUID>> references = ArgumentCaptor.forClass(Collection.class);
        verify(evidence).removeBySourceReferences(eq(learner), eq(sources), references.capture());
        return references.getValue();
    }

    @Test
    void aLessonEssayTakesBackTheRowsOfItsOwnSubmissionForEveryPointItDecided() {
        WritingSubmission essay = AiResultReportFixtures.lessonEssay(learner, prompt,
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());
        when(evidence.removeBySourceReferences(eq(learner), any(), anyCollection())).thenReturn(Set.of(taskPoint));

        Set<UUID> lost = drop.drop(learner, new ReportedResult.Writing(essay));

        assertThat(lost).containsExactly(taskPoint);
        assertThat(removedReferences(EnumSet.of(EvidenceSource.LESSON_WRITING))).containsExactlyInAnyOrder(
                LessonEvidenceReference.forWriting(essay.id(), taskPoint),
                LessonEvidenceReference.forWriting(essay.id(), criterionPoint));
        verifyNoInteractions(attempts, speaking, assessmentEssays);
    }

    @Test
    void aFreeEssayWroteNoEvidence() {
        WritingSubmission essay = AiResultReportFixtures.freeEssay(learner, prompt,
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());

        assertThat(drop.drop(learner, new ReportedResult.Writing(essay))).isEmpty();

        verifyNoInteractions(evidence, attempts);
    }

    private PracticeAttempt submittedAttempt(UUID attemptId, UUID submitRequest) {
        PracticeAttempt attempt = mock(PracticeAttempt.class);
        when(attempt.requestId()).thenReturn(submitRequest);
        when(attempts.findOwned(learner, attemptId)).thenReturn(Optional.of(attempt));
        return attempt;
    }

    @Test
    void aPracticeEssayTakesBackOnlyTheRowsThatAttemptWroteForThatQuestion() {
        UUID attemptId = UUID.randomUUID();
        UUID submitRequest = UUID.randomUUID();
        submittedAttempt(attemptId, submitRequest);
        WritingSubmission essay = AiResultReportFixtures.practiceEssay(learner, attemptId, prompt,
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());
        UUID ownPractice = LessonEvidenceReference.forPracticeSet(submitRequest, question, taskPoint);
        UUID ownTrap = LessonEvidenceReference.forPracticeSet(submitRequest, question, criterionPoint);
        // The same question and point, written by another attempt of the learner.
        UUID otherAttempt = LessonEvidenceReference.forPracticeSet(UUID.randomUUID(), question, taskPoint);
        when(evidence.findByQuestionVersions(eq(learner), eq(List.of(question)), any())).thenReturn(List.of(
                new StoredEvidence(taskPoint, EvidenceSource.PRACTICE_SET, ownPractice, question),
                new StoredEvidence(criterionPoint, EvidenceSource.ERROR_TRAP, ownTrap, question),
                new StoredEvidence(taskPoint, EvidenceSource.PRACTICE_SET, otherAttempt, question)));
        Set<EvidenceSource> sources = EnumSet.of(EvidenceSource.PRACTICE_SET, EvidenceSource.ERROR_TRAP);
        when(evidence.removeBySourceReferences(eq(learner), eq(sources), anyCollection()))
                .thenReturn(Set.of(taskPoint, criterionPoint));

        Set<UUID> lost = drop.drop(learner, new ReportedResult.Writing(essay));

        assertThat(lost).containsExactlyInAnyOrder(taskPoint, criterionPoint);
        assertThat(removedReferences(sources)).containsExactlyInAnyOrder(ownPractice, ownTrap)
                .doesNotContain(otherAttempt);
    }

    /** The attempt of a Writing review: free, and never submitted as a set, so it has no submit request. */
    private PracticeAttempt reviewAttempt() {
        PracticeAttempt attempt = PracticeAttempt.startFree(UUID.randomUUID(), learner, taskPoint,
                Set.of(LearningSkill.WRITING), UUID.randomUUID(), UUID.randomUUID(), AiResultReportFixtures.NOW);
        when(attempts.findOwned(learner, attempt.id())).thenReturn(Optional.of(attempt));
        return attempt;
    }

    @Test
    void theEssayOfAWritingReviewTakesBackTheRowsKeyedByTheEssayAndNoOthers() {
        PracticeAttempt attempt = reviewAttempt();
        WritingSubmission essay = AiResultReportFixtures.practiceEssay(learner, attempt.id(), prompt,
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());
        when(evidence.removeBySourceReferences(eq(learner), any(), anyCollection()))
                .thenReturn(Set.of(taskPoint, criterionPoint));

        Set<UUID> lost = drop.drop(learner, new ReportedResult.Writing(essay));

        assertThat(lost).containsExactlyInAnyOrder(taskPoint, criterionPoint);
        assertThat(removedReferences(EnumSet.of(EvidenceSource.PRACTICE_SET))).containsExactlyInAnyOrder(
                LessonEvidenceReference.forWriting(essay.id(), taskPoint),
                LessonEvidenceReference.forWriting(essay.id(), criterionPoint));
        verify(evidence, never()).findByQuestionVersions(any(), any(), any());
    }

    @Test
    void theEssayOfAWritingReviewGivesItsPromptBackSoTheNextEssayOnItCountsExactlyOnce() {
        PracticeAttempt attempt = reviewAttempt();
        WritingSubmission reported = AiResultReportFixtures.practiceEssay(learner, attempt.id(),
                AiResultReportFixtures.prompt(question, questionId, List.of(taskPoint)),
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());
        WritingMasteryCounting counting = InMemoryCountedPrompts.countingOver(counted);
        assertThat(counting.claim(learner, questionId, CountedPrompt.Source.PRACTICE, reported.id())).isTrue();
        when(evidence.removeBySourceReferences(eq(learner), any(), anyCollection())).thenReturn(Set.of(taskPoint));

        Set<UUID> lost = drop.drop(learner, new ReportedResult.Writing(reported));

        assertThat(lost).containsExactly(taskPoint);
        assertThat(counted.find(learner, questionId)).isEmpty();
        UUID next = UUID.randomUUID();
        UUID another = UUID.randomUUID();
        assertThat(counting.claim(learner, questionId, CountedPrompt.Source.PRACTICE, next)).isTrue();
        assertThat(counting.claim(learner, questionId, CountedPrompt.Source.PRACTICE, another)).isFalse();
        assertThat(counted.find(learner, questionId).orElseThrow().submissionRef()).isEqualTo(next);
    }

    @Test
    void aPracticeEssayOfAnAttemptNotSubmittedYetWroteNothing() {
        UUID attemptId = UUID.randomUUID();
        submittedAttempt(attemptId, null);
        WritingSubmission essay = AiResultReportFixtures.practiceEssay(learner, attemptId, prompt,
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());

        assertThat(drop.drop(learner, new ReportedResult.Writing(essay))).isEmpty();

        verifyNoInteractions(evidence);
    }

    @Test
    void aPracticeSpeakingSubmissionTakesBackTheRowsOfItsQuestionsFromTheAttemptSubmitRequest() {
        UUID attemptId = UUID.randomUUID();
        UUID submitRequest = UUID.randomUUID();
        submittedAttempt(attemptId, submitRequest);
        SpeakingSubmission submission = AiResultReportFixtures.speaking(learner, attemptId,
                SpeakingSubmissionStatus.GRADED, 5, UUID.randomUUID(), question);
        when(speaking.findLatestForAttempt(learner, attemptId)).thenReturn(Optional.of(submission));
        UUID spoken = LessonEvidenceReference.forPracticeSet(submitRequest, question, taskPoint);
        UUID someoneElsesRow = UUID.randomUUID();
        when(evidence.findByQuestionVersions(eq(learner), eq(List.of(question)), any())).thenReturn(List.of(
                new StoredEvidence(taskPoint, EvidenceSource.LESSON_SPEAKING, spoken, question),
                new StoredEvidence(taskPoint, EvidenceSource.ERROR_TRAP, someoneElsesRow, question)));
        Set<EvidenceSource> sources = EnumSet.of(EvidenceSource.LESSON_SPEAKING, EvidenceSource.ERROR_TRAP);
        when(evidence.removeBySourceReferences(eq(learner), eq(sources), anyCollection())).thenReturn(Set.of(taskPoint));

        Set<UUID> lost = drop.drop(learner, new ReportedResult.Speaking(submission));

        assertThat(lost).containsExactly(taskPoint);
        assertThat(removedReferences(sources)).containsExactly(spoken);
    }

    @Test
    void anOlderSpeakingSubmissionOfTheAttemptWroteNoEvidence() {
        UUID attemptId = UUID.randomUUID();
        submittedAttempt(attemptId, UUID.randomUUID());
        SpeakingSubmission older = AiResultReportFixtures.speaking(learner, attemptId, SpeakingSubmissionStatus.GRADED,
                5, UUID.randomUUID(), question);
        SpeakingSubmission newest = AiResultReportFixtures.speaking(learner, attemptId, SpeakingSubmissionStatus.GRADED,
                5, UUID.randomUUID(), question);
        when(speaking.findLatestForAttempt(learner, attemptId)).thenReturn(Optional.of(newest));

        assertThat(drop.drop(learner, new ReportedResult.Speaking(older))).isEmpty();

        verify(evidence, never()).removeBySourceReferences(any(), any(), any());
    }

    @Test
    void aFreeSpeakingSubmissionWroteNoEvidence() {
        SpeakingSubmission free = AiResultReportFixtures.speaking(learner, null, SpeakingSubmissionStatus.GRADED, 5,
                UUID.randomUUID(), question);

        assertThat(drop.drop(learner, new ReportedResult.Speaking(free))).isEmpty();

        verifyNoInteractions(evidence, attempts, speaking);
    }

    @Test
    void anAssessmentEssayTakesBackTheRowsOfItsItemInTheAppliedResultVersion() {
        UUID attemptId = UUID.randomUUID();
        UUID resultId = UUID.randomUUID();
        UUID itemResult = UUID.randomUUID();
        EssayRecord record = new EssayRecord(attemptId, question, "Stem", "GRADED", "{}");
        when(assessmentEssays.findEvidenceKey(learner, attemptId, question)).thenReturn(Optional.of(
                new EvidenceKey(2, resultId, itemResult, List.of(taskPoint, criterionPoint))));
        Set<EvidenceSource> sources = EnumSet.of(EvidenceSource.ASSESSMENT);
        when(evidence.removeBySourceReferences(eq(learner), eq(sources), anyCollection())).thenReturn(Set.of(taskPoint));

        Set<UUID> lost = drop.drop(learner, new ReportedResult.AssessmentEssay(record, null));

        assertThat(lost).containsExactly(taskPoint);
        assertThat(removedReferences(sources)).containsExactlyInAnyOrder(
                LessonEvidenceReference.forAssessment(resultId, 2, itemResult, taskPoint),
                LessonEvidenceReference.forAssessment(resultId, 2, itemResult, criterionPoint));
    }

    @Test
    void aLessonEssayThatCountedForItsPromptGivesThePromptBackSoALaterEssayCanCount() {
        WritingSubmission essay = AiResultReportFixtures.lessonEssay(learner,
                AiResultReportFixtures.prompt(question, questionId, List.of(taskPoint)),
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());
        counted.claim(learner, questionId, CountedPrompt.Source.LESSON, essay.id(), AiResultReportFixtures.NOW);

        drop.drop(learner, new ReportedResult.Writing(essay));

        assertThat(counted.find(learner, questionId)).isEmpty();
    }

    @Test
    void anEssayThatDidNotCountLeavesThePromptWithTheEssayThatHoldsIt() {
        UUID holder = UUID.randomUUID();
        counted.claim(learner, questionId, CountedPrompt.Source.LESSON, holder, AiResultReportFixtures.NOW);
        WritingSubmission revision = AiResultReportFixtures.lessonEssay(learner,
                AiResultReportFixtures.prompt(question, questionId, List.of(taskPoint)),
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());

        drop.drop(learner, new ReportedResult.Writing(revision));

        assertThat(counted.find(learner, questionId).orElseThrow().submissionRef()).isEqualTo(holder);
    }

    @Test
    void aPracticeEssayThatCountedForItsPromptGivesThePromptBackEvenWhenItsSetWroteNoRows() {
        UUID attemptId = UUID.randomUUID();
        submittedAttempt(attemptId, UUID.randomUUID());
        WritingSubmission essay = AiResultReportFixtures.practiceEssay(learner, attemptId,
                AiResultReportFixtures.prompt(question, questionId, List.of(taskPoint)),
                AiResultReportFixtures.grade(criterionPoint), 3, UUID.randomUUID());
        counted.claim(learner, questionId, CountedPrompt.Source.PRACTICE, essay.id(), AiResultReportFixtures.NOW);

        drop.drop(learner, new ReportedResult.Writing(essay));

        assertThat(counted.find(learner, questionId)).isEmpty();
    }

    @Test
    void anAssessmentEssayThatCountedGivesItsPromptBack() {
        UUID attemptId = UUID.randomUUID();
        EssayRecord record = new EssayRecord(attemptId, question, "Stem", "GRADED", "{}");
        // A test essay's prompt is told by the question version the test served.
        counted.claim(learner, question, CountedPrompt.Source.ASSESSMENT,
                WritingMasteryCounting.assessmentRef(attemptId, question), AiResultReportFixtures.NOW);

        drop.drop(learner, new ReportedResult.AssessmentEssay(record, null));

        assertThat(counted.find(learner, question)).isEmpty();
    }

    @Test
    void anAssessmentResultAppliedBeforeTheResultIdWasKeptIsLeftAlone() {
        UUID attemptId = UUID.randomUUID();
        EssayRecord record = new EssayRecord(attemptId, question, "Stem", "GRADED", "{}");
        when(assessmentEssays.findEvidenceKey(learner, attemptId, question)).thenReturn(Optional.of(
                new EvidenceKey(1, null, UUID.randomUUID(), List.of(taskPoint))));

        assertThat(drop.drop(learner, new ReportedResult.AssessmentEssay(record, null))).isEmpty();

        verifyNoInteractions(evidence);
    }

    @Test
    void anAssessmentEssayWhoseResultWasNeverAppliedWroteNothing() {
        UUID attemptId = UUID.randomUUID();
        EssayRecord record = new EssayRecord(attemptId, question, "Stem", "GRADED", "{}");
        when(assessmentEssays.findEvidenceKey(learner, attemptId, question)).thenReturn(Optional.empty());

        assertThat(drop.drop(learner, new ReportedResult.AssessmentEssay(record, null))).isEmpty();

        verifyNoInteractions(evidence);
    }
}
