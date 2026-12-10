package com.ieltspath.learning.application.review.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.mastery.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.application.review.result.DiagnosticProbeSubmissionResult;
import com.ieltspath.learning.application.review.service.DiagnosticFlow;
import com.ieltspath.learning.application.review.service.DiagnosticPreparation;
import com.ieltspath.learning.application.review.service.ErrorTrapReviews;
import com.ieltspath.learning.application.review.service.TrapReviewCompletion;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePointMapping;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Option;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.DiagnosticRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.DiagnosticProbe;
import com.ieltspath.learning.domain.review.vo.DiagnosticSession;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SubmitDiagnosticProbeUseCaseTest {
    private final UUID user = UUID.randomUUID();
    private final UUID sessionId = UUID.randomUUID();
    private final UUID probeId = UUID.randomUUID();
    private final UUID kp = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();

    private final LearnerLock lock = mock(LearnerLock.class);
    private final DiagnosticRepository diagnostics = mock(DiagnosticRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final ErrorTrapEvidence errorTrapEvidence = mock(ErrorTrapEvidence.class);
    private final DiagnosticPreparation preparation = mock(DiagnosticPreparation.class);
    private final TrapReviewCompletion trapReviews = mock(TrapReviewCompletion.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ObjectMapper json = new ObjectMapper();
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final QuestionEvents questionEvents = mock(QuestionEvents.class);
    private final KnowledgePointCatalogRepository catalog = mock(KnowledgePointCatalogRepository.class);

    private SubmitDiagnosticProbeUseCase useCase;
    private PackageVersion version;
    private DiagnosticProbe open;

    @BeforeEach
    void wire() {
        useCase = new SubmitDiagnosticProbeUseCase(lock, diagnostics, attempts, reviews, content,
                evidence, questionEvents, mock(MasteryProfileUpdater.class),
                mock(DiagnosticFlow.class), errorTrapEvidence, preparation, json, transactionManager, trapReviews,
                new WritingObjectiveFilter(catalog));
        version = practiceSet();
        open = probe(DiagnosticProbe.Status.OPEN, null);
        DiagnosticSession session = new DiagnosticSession(sessionId, user, UUID.randomUUID(), UUID.randomUUID(),
                DiagnosticSession.Status.PROBING, List.of(), null, null, null);
        when(diagnostics.findSession(user, sessionId)).thenReturn(Optional.of(session));
        when(diagnostics.findProbe(sessionId, probeId)).thenReturn(Optional.of(open));
        when(attempts.revealedPackageIds(user)).thenReturn(Set.of());
        when(reviews.assignedPackageIds(user)).thenReturn(List.of());
        when(content.getPackageVersion(versionId)).thenReturn(version);
        when(errorTrapEvidence.loadIfNeeded(anyBoolean())).thenReturn(null);
        when(errorTrapEvidence.errorTexts(anyCollection())).thenReturn(Map.of());
        when(preparation.forSources(eq(user), anyList()))
                .thenReturn(new DiagnosticFlow.Prepared(Map.of(), Map.of(), Map.of()));
        when(preparation.describeOnly()).thenReturn(new DiagnosticFlow.Prepared(Map.of(), Map.of(), Map.of()));
    }

    @Test
    void errorPatternReviewsAreCreatedOnlyAfterTheSubmissionCommits() {
        var due = List.of(new ErrorTrapReviews.DueTrap(UUID.randomUUID(), "TFNG_NG_AS_FALSE", UUID.randomUUID()));
        when(errorTrapEvidence.dueReviews(eq(user), any())).thenReturn(due);
        SubmitExerciseCommand command = answers("B", "B", "B");

        DiagnosticProbeSubmissionResult result = useCase.execute(user, sessionId, probeId, command);

        assertFalse(result.passed());
        InOrder order = inOrder(transactionManager, trapReviews);
        order.verify(transactionManager).commit(any());
        order.verify(trapReviews).run(eq(user), isNull(), eq(due), isNull());
        verify(errorTrapEvidence, never()).createReviews(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aWritingPointProbedByChoiceItemsWritesEvidenceAndLogsEveryAnswer(boolean correct) {
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(kp, UUID.randomUUID(), true, LearningSkill.WRITING)));

        String answer = correct ? "A" : "B";
        useCase.execute(user, sessionId, probeId, answers(answer, answer, answer));

        verify(evidence).append(eq(user), argThat(rows -> rows.size() == 3 && rows.stream().allMatch(row ->
                kp.equals(row.knowledgePointId()) && row.correct() == correct)));
        verify(questionEvents).record(argThat(logged -> logged.size() == 3));
    }

    @Test
    void aReadingPointProbedByChoiceItemsStillWritesEvidence() {
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(kp, UUID.randomUUID(), true, LearningSkill.READING)));

        useCase.execute(user, sessionId, probeId, answers("B", "B", "B"));

        verify(evidence).append(eq(user), argThat(rows -> rows.size() == 3));
    }

    @Test
    void replayingAnAnsweredProbeReturnsTheStoredResponseWithoutCallingContent() throws Exception {
        SubmitExerciseCommand command = answers("A", "A", "A");
        UUID requestId = command.requestId();
        DiagnosticProbeSubmissionResult stored = new DiagnosticProbeSubmissionResult(probeId, true, 3, 3, List.of(),
                null, "CONCLUDED", List.of());
        when(diagnostics.findProbe(sessionId, probeId))
                .thenReturn(Optional.of(probe(DiagnosticProbe.Status.ANSWERED, requestId)));
        when(diagnostics.probeResponse(probeId)).thenReturn(Optional.of(json.writeValueAsString(stored)));

        assertEquals(stored, useCase.execute(user, sessionId, probeId, command));

        verifyNoInteractions(content, preparation, transactionManager, trapReviews);
    }

    @Test
    void aProbeAnsweredByAnotherRequestIsClosedBeforeContentIsAsked() {
        when(diagnostics.findProbe(sessionId, probeId))
                .thenReturn(Optional.of(probe(DiagnosticProbe.Status.ANSWERED, UUID.randomUUID())));

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.execute(user, sessionId, probeId, answers("A", "A", "A")));

        assertEquals("PROBE_CLOSED", refused.getCode());
        verifyNoInteractions(content, preparation, transactionManager, trapReviews);
    }

    @Test
    void aSetSeenElsewhereClosesTheProbeBeforeContentIsAsked() {
        when(attempts.revealedPackageIds(user)).thenReturn(Set.of(packageId));

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.execute(user, sessionId, probeId, answers("A", "A", "A")));

        assertEquals("PROBE_CLOSED", refused.getCode());
        verifyNoInteractions(content, preparation, transactionManager, trapReviews);
    }

    @Test
    void aRemovedPackageVersionClosesTheProbeWithoutOpeningATransaction() {
        when(content.getPackageVersion(versionId)).thenThrow(new LearningRequestException(404, "NOT_FOUND", "gone"));

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.execute(user, sessionId, probeId, answers("A", "A", "A")));

        assertEquals(409, refused.getStatus());
        assertEquals("PROBE_CLOSED", refused.getCode());
        verifyNoInteractions(preparation, transactionManager, trapReviews);
    }

    @Test
    void anUnavailableContentServiceFailsBeforeAnyTransactionOrLock() {
        when(content.getPackageVersion(versionId)).thenThrow(new LearningRequestException(503, "CONTENT_UNAVAILABLE", "down"));

        LearningRequestException failure = assertThrows(LearningRequestException.class,
                () -> useCase.execute(user, sessionId, probeId, answers("A", "A", "A")));

        assertEquals(503, failure.getStatus());
        verifyNoInteractions(preparation, transactionManager, trapReviews, lock);
    }

    @Test
    void anOpeningFailureOfTheFollowUpProbesCreatesNoReviewsAndStoresNothing() {
        when(preparation.forSources(eq(user), anyList()))
                .thenThrow(new LearningRequestException(503, "CONTENT_UNAVAILABLE", "down"));

        assertThrows(LearningRequestException.class,
                () -> useCase.execute(user, sessionId, probeId, answers("B", "B", "B")));

        verifyNoInteractions(transactionManager, trapReviews, lock);
        verify(diagnostics, never()).answerProbe(any(), anyInt(), anyInt(), anyBoolean(), any());
    }

    @Test
    void aProbeThatChangedUnderTheLockIsReadAgainAndNeverMakesReviewsWhenItStaysChanged() {
        DiagnosticProbe changed = new DiagnosticProbe(probeId, sessionId, kp, null, 1, packageId, UUID.randomUUID(),
                DiagnosticProbe.Status.OPEN, null, null, null, null, null);
        when(diagnostics.findProbe(sessionId, probeId))
                .thenReturn(Optional.of(open), Optional.of(changed), Optional.of(open), Optional.of(changed));

        LearningRequestException failure = assertThrows(LearningRequestException.class,
                () -> useCase.execute(user, sessionId, probeId, answers("B", "B", "B")));

        assertEquals("PROBE_CLOSED", failure.getCode());
        verify(content, org.mockito.Mockito.times(2)).getPackageVersion(versionId);
        verifyNoInteractions(trapReviews);
    }

    private DiagnosticProbe probe(DiagnosticProbe.Status status, UUID requestId) {
        return new DiagnosticProbe(probeId, sessionId, kp, null, 1, packageId, versionId, status,
                status == DiagnosticProbe.Status.ANSWERED ? 3 : null, status == DiagnosticProbe.Status.ANSWERED ? 3 : null,
                status == DiagnosticProbe.Status.ANSWERED ? Boolean.TRUE : null, requestId, null);
    }

    private PackageVersion practiceSet() {
        List<Item> items = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            items.add(new Item(UUID.randomUUID(), index + 1, "Choose",
                    List.of(new Option("A", "Correct", 1), new Option("B", "Wrong", 2)),
                    Map.of("type", "CHOICE", "correct", "A"), "Because A", "Look again", BigDecimal.ONE,
                    List.of(new KnowledgePointMapping(kp, BigDecimal.ONE))));
        }
        return new PackageVersion(versionId, packageId, "PRACTICE_SET", null, Map.of(),
                List.of(new Section(UUID.randomUUID(), "Practice", "READING", null, 1, "Passage", items)));
    }

    private SubmitExerciseCommand answers(String... values) {
        List<Item> items = version.sections().getFirst().items();
        List<SubmitExerciseCommand.Answer> answers = new ArrayList<>();
        for (int index = 0; index < items.size(); index++) {
            answers.add(new SubmitExerciseCommand.Answer(items.get(index).questionVersionId(), values[index]));
        }
        return new SubmitExerciseCommand(UUID.randomUUID(), answers);
    }
}
