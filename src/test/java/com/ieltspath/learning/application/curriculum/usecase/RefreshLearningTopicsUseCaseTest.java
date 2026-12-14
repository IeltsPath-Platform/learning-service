package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.aggregate.LearnerCurriculum;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.application.curriculum.service.TopicCompletion;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A topic that lost its test after its lessons were finished is passed when the learner's topics are read. */
class RefreshLearningTopicsUseCaseTest {
    private final CurriculumContent content = mock(CurriculumContent.class);
    private final LearnerCurriculumRepository curricula = mock(LearnerCurriculumRepository.class);
    private final LearnerCurriculum curriculum = mock(LearnerCurriculum.class);
    private final LessonProgressRepository lessons = mock(LessonProgressRepository.class);
    private final TopicCompletion completion = mock(TopicCompletion.class);
    private final RefreshLearningTopicsUseCase useCase = new RefreshLearningTopicsUseCase(content,
            mock(LearnerLock.class), curricula, mock(KnowledgePointCatalogRepository.class), lessons,
            mock(ReviewItemRepository.class), completion, mock(PlatformTransactionManager.class));
    private final UUID user = UUID.randomUUID();
    private final UUID topic = UUID.randomUUID();

    private void given(boolean hasTest, int completed) {
        when(content.getTopicSequence(true)).thenReturn(List.of(new LearningContentClient.Topic(topic, "T1", "Topic", 1,
                null, List.of(), null, hasTest, null, null, true, 2, null)));
        when(curricula.find(user)).thenReturn(curriculum);
        when(curriculum.statuses()).thenReturn(Map.of(topic, TopicStatus.IN_PROGRESS));
        when(lessons.completedCountsByTopic(user)).thenReturn(Map.of(topic, completed));
    }

    @Test
    void checksATopicWithoutTestWhoseLessonsAreAllDone() {
        given(false, 2);

        useCase.execute(user);

        verify(completion).onLessonCompleted(eq(user), eq(topic), any());
    }

    @Test
    void leavesATopicWithATestOrWithLessonsLeft() {
        given(true, 2);
        useCase.execute(user);
        given(false, 1);
        useCase.execute(user);

        verify(completion, never()).onLessonCompleted(any(), any(), any());
    }
}