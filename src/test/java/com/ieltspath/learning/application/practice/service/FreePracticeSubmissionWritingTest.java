package com.ieltspath.learning.application.practice.service;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.gamification.service.GamificationRecorder;
import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.mastery.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePointMapping;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Section;
import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.shared.service.RemoteReads;
import com.ieltspath.learning.domain.gamification.vo.GamificationSummary;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Free practice grades, logs and records mastery evidence for objective Writing answers. */
class FreePracticeSubmissionWritingTest {
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final QuestionEvents questionEvents = mock(QuestionEvents.class);
    private final MasteryProfileUpdater masteryProfiles = mock(MasteryProfileUpdater.class);
    private final GamificationRecorder gamification = mock(GamificationRecorder.class);
    private final HeartsService hearts = mock(HeartsService.class);
    private final KnowledgePointCatalogRepository catalog = mock(KnowledgePointCatalogRepository.class);
    private final FreePracticeSubmission submission = new FreePracticeSubmission(evidence, attempts, questionEvents,
            masteryProfiles, mock(PracticeContent.class), gamification, hearts, mock(ErrorTrapEvidence.class),
            new WritingObjectiveFilter(catalog));

    private final UUID userId = UUID.randomUUID(), attemptId = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID(), versionId = UUID.randomUUID(), kp = UUID.randomUUID();
    private final PracticeAttempt attempt = mock(PracticeAttempt.class);
    private final List<Item> items = List.of(choice(0), choice(1));
    private final SubmitExerciseCommand command = new SubmitExerciseCommand(UUID.randomUUID(), List.of(
            new SubmitExerciseCommand.Answer(items.get(0).questionVersionId(), "B"),
            new SubmitExerciseCommand.Answer(items.get(1).questionVersionId(), "B")));
    private final RemoteReads reads = new RemoteReads().with(RemoteReads.key("packageVersion", versionId),
            new PackageVersion(versionId, packageId, "PRACTICE_SET", null, Map.of(), List.of(
                    new Section(UUID.randomUUID(), "Free", null, null, 0, null, items))));

    FreePracticeSubmissionWritingTest() {
        when(attempt.id()).thenReturn(attemptId);
        when(attempt.packageId()).thenReturn(packageId);
        when(attempt.packageVersionId()).thenReturn(versionId);
        when(attempts.revealedPackageIds(userId)).thenReturn(Set.of());
        when(gamification.recordCorrectAnswers(any(), any(), anyList(), any()))
                .thenReturn(new GamificationSummary(0, false, 0, 1, false));
        when(hearts.lose(eq(userId), anyInt())).thenReturn(new HeartsService.Snapshot(5, 5, null, 5));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void choiceItemsOnAWritingPointWriteEvidenceAndEveryAnswerIsLogged(boolean correct) {
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(kp, UUID.randomUUID(), true, LearningSkill.WRITING)));

        var answers = new SubmitExerciseCommand(UUID.randomUUID(), items.stream().map(item ->
                new SubmitExerciseCommand.Answer(item.questionVersionId(), correct ? "A" : "B")).toList());
        var result = submission.submit(userId, attempt, answers, reads);

        assertTrue(result.response().countedAsEvidence());
        verify(evidence).append(eq(userId), argThat(rows -> rows.size() == 2 && rows.stream().allMatch(row ->
                kp.equals(row.knowledgePointId()) && row.correct() == correct
                        && row.source() == com.ieltspath.learning.domain.mastery.vo.EvidenceSource.FREE_PRACTICE)));
        verify(masteryProfiles).recordEvidence(eq(userId), argThat(rows -> rows.size() == 2), anySet());
        verify(questionEvents).record(argThat(logged -> logged.size() == 2));
    }

    @Test
    void wrongChoiceItemsOnAReadingPointStillWriteEvidence() {
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(kp, UUID.randomUUID(), true, LearningSkill.READING)));

        submission.submit(userId, attempt, command, reads);

        verify(evidence).append(eq(userId), argThat(rows -> rows.size() == 2
                && rows.stream().allMatch(row -> kp.equals(row.knowledgePointId()) && !row.correct())));
    }

    private Item choice(int sortOrder) {
        return new Item(UUID.randomUUID(), sortOrder, "Stem", null, Map.of("type", "CHOICE", "correct", "A"), null,
                BigDecimal.ONE, List.of(new KnowledgePointMapping(kp, BigDecimal.ONE)));
    }
}
