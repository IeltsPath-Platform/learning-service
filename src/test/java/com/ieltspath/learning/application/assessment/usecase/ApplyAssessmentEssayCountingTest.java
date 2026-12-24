package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.assessment.command.AssessmentResult;
import com.ieltspath.learning.application.assessment.command.AssessmentResult.ItemResult;
import com.ieltspath.learning.application.assessment.command.AssessmentResult.KnowledgePointJudgment;
import com.ieltspath.learning.application.assessment.port.AssessmentResultLog;
import com.ieltspath.learning.application.assessment.service.CourseOutcomeService;
import com.ieltspath.learning.application.assessment.service.PlacementAssignmentCompleter;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.application.review.service.ReviewReevaluation;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.writing.port.AssessmentEssayLookup;
import com.ieltspath.learning.application.writing.service.InMemoryCountedPrompts;
import com.ieltspath.learning.application.writing.service.WritingMasteryCounting;
import com.ieltspath.learning.domain.assessment.repository.CourseTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.LearnerPlacementRepository;
import com.ieltspath.learning.domain.assessment.repository.PracticeTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.TopicTestAssignmentRepository;
import com.ieltspath.learning.domain.curriculum.repository.CourseProgressRepository;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgeEvidence;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** An essay of a topic or course test counts toward mastery once per prompt; the test's other items are unaffected. */
class ApplyAssessmentEssayCountingTest {
    private final LearnerLock lock = mock(LearnerLock.class);
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final AssessmentResultLog results = mock(AssessmentResultLog.class);
    private final ReviewReevaluation reviews = mock(ReviewReevaluation.class);
    private final AssessmentEssayLookup essays = mock(AssessmentEssayLookup.class);
    private final InMemoryCountedPrompts counted = new InMemoryCountedPrompts();
    private final KnowledgePointCatalogRepository catalog = mock(KnowledgePointCatalogRepository.class);
    private final ApplyAssessmentResultUseCase useCase = new ApplyAssessmentResultUseCase(lock, evidence,
            mock(LearnerCurriculumRepository.class), results, mock(TopicTestAssignmentRepository.class), reviews,
            mock(LearnerPlacementRepository.class), mock(CourseProgressRepository.class),
            mock(CourseTestAssignmentRepository.class), mock(PracticeTestAssignmentRepository.class),
            mock(PlacementAssignmentCompleter.class), mock(QuestionEvents.class), mock(MasteryProfileUpdater.class),
            mock(CourseOutcomeService.class), essays, InMemoryCountedPrompts.countingOver(counted),
            new WritingObjectiveFilter(catalog),
            mock(com.ieltspath.learning.application.mockexam.usecase.RefundMockExamFeeUseCase.class));

    private final UUID user = UUID.randomUUID();
    private final UUID essayQuestion = UUID.randomUUID(), choiceQuestion = UUID.randomUUID();
    private final UUID writingKp = UUID.randomUUID(), readingKp = UUID.randomUUID();
    private final UUID drilledWritingKp = UUID.randomUUID(), trapKp = UUID.randomUUID();

    @Test
    void aWrongWritingChoiceWritesEvidenceButOnlyTheEssayAndOtherSkillsAreReviewed() {
        UUID attempt = UUID.randomUUID();
        essaysOf(attempt);
        when(catalog.findByIds(any())).thenReturn(List.of(entry(drilledWritingKp, LearningSkill.WRITING),
                entry(readingKp, LearningSkill.READING)));

        useCase.execute(result(attempt, 1, essayItem("PASS"), choiceItemOn(false, drilledWritingKp, readingKp)));

        List<KnowledgeEvidence> written = appended(1).getFirst();
        assertThat(written).extracting(KnowledgeEvidence::knowledgePointId)
                .containsExactlyInAnyOrder(writingKp, readingKp, drilledWritingKp);
        assertThat(rowOf(written, drilledWritingKp).correct()).isFalse();
        ArgumentCaptor<Set<UUID>> considered = setCaptor();
        ArgumentCaptor<Set<UUID>> wrong = setCaptor();
        verify(reviews).execute(eq(user), considered.capture(), wrong.capture());
        assertThat(considered.getValue()).as("objective Writing is excluded from ordinary reviews")
                .containsExactlyInAnyOrder(writingKp, readingKp);
        assertThat(wrong.getValue()).containsExactly(readingKp);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void objectiveWritingEvidenceDoesNotBecomeAnOrdinaryReviewCandidate(boolean correct) {
        when(catalog.findByIds(any())).thenReturn(List.of(entry(drilledWritingKp, LearningSkill.WRITING)));

        useCase.execute(result(UUID.randomUUID(), 1, choiceItemOn(correct, drilledWritingKp)));

        assertThat(appended(1).getFirst()).singleElement().satisfies(row -> {
            assertThat(row.knowledgePointId()).isEqualTo(drilledWritingKp);
            assertThat(row.correct()).isEqualTo(correct);
            assertThat(row.source()).isEqualTo(com.ieltspath.learning.domain.mastery.vo.EvidenceSource.ASSESSMENT);
        });
        verify(reviews).execute(user, Set.of(), Set.of());
    }

    @Test
    void anEssayOnAWritingPointKeepsItsEvidenceEvenThoughTheCatalogCallsThePointWriting() {
        UUID attempt = UUID.randomUUID();
        essaysOf(attempt);
        when(catalog.findByIds(any())).thenReturn(List.of(entry(writingKp, LearningSkill.WRITING)));

        useCase.execute(result(attempt, 1, essayItem("FAIL")));

        assertThat(appended(1).getFirst()).singleElement().satisfies(row -> {
            assertThat(row.knowledgePointId()).isEqualTo(writingKp);
            assertThat(row.correct()).isFalse();
        });
    }

    @Test
    void aChoiceItemOnAnErrorTrapPointOfWritingKeepsItsEvidence() {
        UUID attempt = UUID.randomUUID();
        essaysOf(attempt);
        when(catalog.findByIds(any())).thenReturn(List.of(new KnowledgePointCatalogEntry(trapKp, UUID.randomUUID(),
                true, LearningSkill.WRITING, null, drilledWritingKp, "SUBJECT_VERB")));

        useCase.execute(result(attempt, 1, choiceItemOn(false, trapKp)));

        assertThat(appended(1).getFirst()).singleElement()
                .satisfies(row -> assertThat(row.knowledgePointId()).isEqualTo(trapKp));
    }

    private static KnowledgePointCatalogEntry entry(UUID knowledgePoint, LearningSkill skill) {
        return new KnowledgePointCatalogEntry(knowledgePoint, UUID.randomUUID(), true, skill);
    }

    @Test
    void theFirstEssayOfATestWritesEvidenceForItsQuestionVersionAndTakesThePrompt() {
        UUID attempt = UUID.randomUUID();
        essaysOf(attempt);

        useCase.execute(result(attempt, 1, essayItem("FAIL"), choiceItem(true)));

        List<KnowledgeEvidence> written = appended(1).getFirst();
        assertThat(written).hasSize(2);
        KnowledgeEvidence essayRow = rowOf(written, writingKp);
        assertThat(essayRow.correct()).isFalse();
        assertThat(essayRow.questionVersionId()).isEqualTo(essayQuestion);
        assertThat(rowOf(written, readingKp).questionVersionId()).as("other items are unchanged").isNull();
        CountedPrompt held = counted.find(user, essayQuestion).orElseThrow();
        assertThat(held.source()).isEqualTo(CountedPrompt.Source.ASSESSMENT);
        assertThat(held.submissionRef()).isEqualTo(WritingMasteryCounting.assessmentRef(attempt, essayQuestion));
    }

    @Test
    void retakingTheTestWritesNoSecondEssayEvidenceButItsOtherItemsStillCount() {
        UUID first = UUID.randomUUID(), retake = UUID.randomUUID();
        essaysOf(first);
        essaysOf(retake);
        useCase.execute(result(first, 1, essayItem("FAIL"), choiceItem(true)));

        useCase.execute(result(retake, 1, essayItem("PASS"), choiceItem(false)));

        List<KnowledgeEvidence> second = appended(2).get(1);
        assertThat(second).extracting(KnowledgeEvidence::knowledgePointId).containsExactly(readingKp);
        ArgumentCaptor<Set<UUID>> considered = setCaptor();
        ArgumentCaptor<Set<UUID>> wrong = setCaptor();
        verify(reviews, times(2)).execute(eq(user), considered.capture(), wrong.capture());
        assertThat(considered.getAllValues().get(1)).containsExactly(readingKp);
        assertThat(wrong.getAllValues().get(1)).containsExactly(readingKp);
        assertThat(counted.find(user, essayQuestion).orElseThrow().submissionRef())
                .isEqualTo(WritingMasteryCounting.assessmentRef(first, essayQuestion));
    }

    @Test
    void aRegradeOfTheCountingAttemptReplacesItsEvidenceInsteadOfLosingIt() {
        UUID attempt = UUID.randomUUID();
        essaysOf(attempt);
        useCase.execute(result(attempt, 1, essayItem("FAIL")));
        when(results.appliedVersion(user, attempt)).thenReturn(Optional.of(1));

        useCase.execute(result(attempt, 2, essayItem("PASS")));

        List<KnowledgeEvidence> regraded = appended(2).get(1);
        assertThat(regraded).singleElement().satisfies(row -> {
            assertThat(row.knowledgePointId()).isEqualTo(writingKp);
            assertThat(row.correct()).isTrue();
        });
    }

    @Test
    void anEssayTheGraderCouldNotJudgeTakesNoPrompt() {
        UUID attempt = UUID.randomUUID();
        essaysOf(attempt);

        useCase.execute(result(attempt, 1, essayItem("NOT_ASSESSED")));

        assertThat(counted.find(user, essayQuestion)).isEmpty();
        verify(evidence).append(eq(user), eq(List.of()));
    }

    @Test
    void anEssayOnlyAnExaminerGradesWritesNoEvidenceAndTakesNoPrompt() {
        UUID attempt = UUID.randomUUID();
        when(essays.essayQuestionVersions(user, attempt)).thenReturn(Set.of());
        when(catalog.findByIds(any())).thenReturn(List.of(entry(writingKp, LearningSkill.WRITING)));

        useCase.execute(result(attempt, 1, essayItem("PASS")));

        assertThat(counted.find(user, essayQuestion)).isEmpty();
        verify(evidence).append(eq(user), eq(List.of()));
    }

    @Test
    void anEssayTheResultNamesCountsAsOneEvenBeforeLearningHasItsOwnCopy() {
        UUID attempt = UUID.randomUUID();
        when(essays.essayQuestionVersions(user, attempt)).thenReturn(Set.of());
        when(catalog.findByIds(any())).thenReturn(List.of(entry(writingKp, LearningSkill.WRITING)));
        ItemResult unnamed = essayItem("FAIL");
        ItemResult named = new ItemResult(unnamed.itemResultId(), essayQuestion, null, unnamed.score(),
                unnamed.maxScore(), unnamed.knowledgePoints(), null, null, true);

        useCase.execute(result(attempt, 1, named));

        assertThat(appended(1).getFirst()).singleElement()
                .satisfies(row -> assertThat(row.questionVersionId()).isEqualTo(essayQuestion));
        assertThat(counted.find(user, essayQuestion)).isPresent();
    }

    @Test
    void aPromptFreedByAnAcceptedReportCountsAgainOnTheNextTest() {
        UUID first = UUID.randomUUID(), later = UUID.randomUUID();
        essaysOf(first);
        essaysOf(later);
        useCase.execute(result(first, 1, essayItem("FAIL")));
        InMemoryCountedPrompts.countingOver(counted).release(user, WritingMasteryCounting.assessmentRef(first, essayQuestion));

        useCase.execute(result(later, 1, essayItem("PASS")));

        assertThat(appended(2).get(1)).singleElement().satisfies(row -> assertThat(row.correct()).isTrue());
        verify(evidence, never()).removeAssessmentEvidence(eq(user), eq(later));
    }

    private void essaysOf(UUID attempt) {
        when(essays.essayQuestionVersions(user, attempt)).thenReturn(Set.of(essayQuestion));
    }

    private ItemResult essayItem(String judgment) {
        return new ItemResult(UUID.randomUUID(), essayQuestion, null, new BigDecimal("5.0"), new BigDecimal("9.0"),
                List.of(new KnowledgePointJudgment(writingKp, judgment)));
    }

    private ItemResult choiceItem(boolean correct) {
        return new ItemResult(UUID.randomUUID(), choiceQuestion, correct, correct ? BigDecimal.ONE : BigDecimal.ZERO,
                BigDecimal.ONE, List.of(new KnowledgePointJudgment(readingKp, null)));
    }

    private ItemResult choiceItemOn(boolean correct, UUID... knowledgePoints) {
        return new ItemResult(UUID.randomUUID(), choiceQuestion, correct, correct ? BigDecimal.ONE : BigDecimal.ZERO,
                BigDecimal.ONE, java.util.Arrays.stream(knowledgePoints)
                        .map(kp -> new KnowledgePointJudgment(kp, null)).toList());
    }

    private AssessmentResult result(UUID attempt, int version, ItemResult... items) {
        return new AssessmentResult(UUID.randomUUID(), user, null, attempt, UUID.randomUUID(), version, "TOPIC_GATE",
                Instant.parse("2026-12-01T10:00:00Z"), List.of(items));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<Set<UUID>> setCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(Set.class);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<List<KnowledgeEvidence>> appended(int times) {
        ArgumentCaptor<List<KnowledgeEvidence>> captor = (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
        verify(evidence, times(times)).append(eq(user), captor.capture());
        return captor.getAllValues();
    }

    private static KnowledgeEvidence rowOf(List<KnowledgeEvidence> rows, UUID knowledgePoint) {
        return rows.stream().filter(row -> row.knowledgePointId().equals(knowledgePoint)).findFirst().orElseThrow();
    }
}
