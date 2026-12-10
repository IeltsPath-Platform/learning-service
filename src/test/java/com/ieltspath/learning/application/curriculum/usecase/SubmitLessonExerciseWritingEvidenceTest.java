package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.curriculum.command.SubmitExerciseCommand;
import com.ieltspath.learning.application.curriculum.port.ExerciseSubmissionLog;
import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.curriculum.service.LessonCompletion;
import com.ieltspath.learning.application.curriculum.service.LessonViewAssembler;
import com.ieltspath.learning.application.gamification.service.GamificationRecorder;
import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.mastery.service.ErrorTrapEvidence;
import com.ieltspath.learning.application.mastery.service.MasteryProfileUpdater;
import com.ieltspath.learning.application.mastery.service.QuestionEvents;
import com.ieltspath.learning.application.mastery.service.WritingObjectiveFilter;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.service.TrapReviewCompletion;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Block;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Question;
import com.ieltspath.learning.domain.curriculum.aggregate.LessonProgress;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.gamification.vo.GamificationSummary;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The first submission of a lesson block is mastery evidence, except for a Writing point: multiple-choice work on it is
 * practice, so the answers are logged and graded but no evidence is written. A lesson block never creates an ordinary
 * weak-point review, so there is none to leave out.
 */
class SubmitLessonExerciseWritingEvidenceTest {
    private final LearnerLock lock = mock(LearnerLock.class);
    private final LessonAccess access = mock(LessonAccess.class);
    private final ExerciseSubmissionLog submissions = mock(ExerciseSubmissionLog.class);
    private final KnowledgeEvidenceRepository evidence = mock(KnowledgeEvidenceRepository.class);
    private final LessonProgressRepository lessons = mock(LessonProgressRepository.class);
    private final QuestionEvents questionEvents = mock(QuestionEvents.class);
    private final MasteryProfileUpdater masteryProfiles = mock(MasteryProfileUpdater.class);
    private final GamificationRecorder gamification = mock(GamificationRecorder.class);
    private final HeartsService hearts = mock(HeartsService.class);
    private final KnowledgePointCatalogRepository catalog = mock(KnowledgePointCatalogRepository.class);
    private final SubmitLessonExerciseUseCase useCase = new SubmitLessonExerciseUseCase(lock, access, submissions,
            evidence, lessons, mock(PracticeProgress.class), mock(LessonViewAssembler.class),
            mock(LessonCompletion.class), questionEvents, masteryProfiles, gamification, hearts,
            mock(ErrorTrapEvidence.class), mock(PlatformTransactionManager.class), mock(TrapReviewCompletion.class),
            new WritingObjectiveFilter(catalog));

    private final UUID userId = UUID.randomUUID(), lessonId = UUID.randomUUID(), blockId = UUID.randomUUID();
    private final UUID questionVersionId = UUID.randomUUID(), kp = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aChoiceAnswerOnAWritingPointWritesNoEvidenceButIsStillLogged(boolean correct) {
        arrangeLesson(LearningSkill.WRITING);

        useCase.execute(userId, lessonId, blockId, new SubmitExerciseCommand(UUID.randomUUID(),
                List.of(new SubmitExerciseCommand.Answer(questionVersionId, correct ? "A" : "B"))));

        verify(evidence).append(eq(userId), argThat(List::isEmpty));
        verify(masteryProfiles).recordEvidence(eq(userId), argThat(List::isEmpty), anySet());
        verify(questionEvents).record(argThat(logged -> logged.size() == 1
                && questionVersionId.equals(logged.getFirst().questionVersionId())));
    }

    @Test
    void aWrongChoiceAnswerOnAReadingPointStillWritesEvidence() {
        arrangeLesson(LearningSkill.READING);

        useCase.execute(userId, lessonId, blockId, wrongAnswer());

        verify(evidence).append(eq(userId), argThat(rows -> rows.size() == 1
                && kp.equals(rows.getFirst().knowledgePointId()) && !rows.getFirst().correct()));
    }

    private SubmitExerciseCommand wrongAnswer() {
        return new SubmitExerciseCommand(UUID.randomUUID(),
                List.of(new SubmitExerciseCommand.Answer(questionVersionId, "B")));
    }

    /** A lesson with one exercise block of one choice question on {@code kp}, whose catalog skill is {@code skill}. */
    private void arrangeLesson(LearningSkill skill) {
        Question question = new Question(questionVersionId, 1, "Stem", List.of(),
                Map.of("type", "CHOICE", "correct", "A"), null, List.of(kp));
        Block block = new Block(blockId, "EXERCISE", 1, null, null, List.of(), List.of(question));
        Lesson lesson = new Lesson(lessonId, UUID.randomUUID(), "L1", "Lesson", "Summary", 1, List.of(kp),
                List.of(block));
        LessonProgress progress = mock(LessonProgress.class);
        when(submissions.find(any())).thenReturn(Optional.empty());
        when(submissions.save(any(), any(), any(), any(), any())).thenReturn(true);
        when(access.load(userId, lessonId)).thenReturn(new LessonAccess.Remote(lesson, List.of(), null, Set.of(), null));
        when(access.authorize(eq(userId), any(LessonAccess.Remote.class)))
                .thenReturn(new LessonAccess.Context(lesson, null, true, Set.of(), List.of()));
        when(access.knownKnowledgePoints(eq(userId), any(), any())).thenReturn(Set.of(kp));
        when(access.refresh(eq(userId), any(), any())).thenReturn(progress);
        when(gamification.recordCorrectAnswers(any(), any(), anyList(), any()))
                .thenReturn(new GamificationSummary(0, false, 0, 1, false));
        when(hearts.lose(eq(userId), anyInt())).thenReturn(new HeartsService.Snapshot(5, 5, null, 5));
        when(catalog.findByIds(any())).thenReturn(List.of(
                new KnowledgePointCatalogEntry(kp, UUID.randomUUID(), true, skill)));
    }
}
