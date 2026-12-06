package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.curriculum.service.LessonAccess;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonSummary;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.service.PaywallGate;
import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.practice.vo.PracticeStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A chặng the learner has not reached yet still lists its lessons, all closed, so the course can be read ahead. */
class GetTopicLessonsLockedTopicTest {
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final LessonAccess access = mock(LessonAccess.class);
    private final LessonProgressRepository progress = mock(LessonProgressRepository.class);
    private final PracticeProgress practice = mock(PracticeProgress.class);
    private final PaywallGate paywall = mock(PaywallGate.class);
    private final PaywallGate.Request request = mock(PaywallGate.Request.class);
    private final GetTopicLessonsUseCase useCase =
            new GetTopicLessonsUseCase(content, content, access, progress, practice, paywall,
                    mock(org.springframework.transaction.PlatformTransactionManager.class));
    private final UUID user = UUID.randomUUID();
    private final UUID topic = UUID.randomUUID();
    private final UUID course = UUID.randomUUID();

    private LessonSummary lesson(String code, int sortOrder, int skillPosition) {
        return new LessonSummary(UUID.randomUUID(), topic, code, "Bài " + code, null, sortOrder, List.of(), List.of(),
                Set.of(LearningSkill.READING), 10, course, LearningSkill.READING, skillPosition);
    }

    private void lockedTopic(boolean hasTest) {
        var progressRow = new TopicProgress(topic, 2, null, LearningSkill.READING, hasTest);
        when(access.topic(org.mockito.ArgumentMatchers.eq(user), org.mockito.ArgumentMatchers.eq(topic), any()))
                .thenReturn(progressRow);
        when(access.status(user, topic)).thenReturn(TopicStatus.LOCKED);
        when(paywall.forLearner(org.mockito.ArgumentMatchers.eq(user), org.mockito.ArgumentMatchers.<Set<UUID>>any()))
                .thenReturn(request);
        when(content.getTopicLessons(topic)).thenReturn(List.of(lesson("L2", 2, 5), lesson("L1", 1, 4)));
        when(request.freePreview(any(), any())).thenReturn(false);
    }

    @Test
    void aLockedTopicListsItsLessonsInOrderAllClosedWithoutTouchingProgress() {
        lockedTopic(false);
        when(request.lessonOpen(any(LessonSummary.class), any())).thenReturn(true);

        var result = useCase.execute(user, topic);

        assertEquals(List.of("L1", "L2"), result.lessons().stream().map(row -> row.code()).toList());
        assertTrue(result.lessons().stream().allMatch(row -> row.status().equals("LOCKED")));
        assertTrue(result.lessons().stream().allMatch(row -> row.practiceStatus() == PracticeStatus.LOCKED));
        assertTrue(result.lessons().stream().allMatch(row -> row.blockingReviewId() == null));
        verify(progress, never()).findByTopic(any(), any());
        verify(practice, never()).forTopic(any(), any(), any());
        verify(practice, never()).forTopic(any(), any(), any(), any());
        verify(content, never()).topicPracticeSets(any());
    }

    @Test
    void aPaywalledLessonOfALockedTopicStaysMarkedSoThePageCanOfferTheUnlock() {
        lockedTopic(false);
        when(request.lessonOpen(any(LessonSummary.class), any())).thenReturn(false);

        var result = useCase.execute(user, topic);

        assertTrue(result.lessons().stream().allMatch(row -> row.paywall()));
    }

    @Test
    void theTestOfALockedTopicIsLockedAndATopicWithoutOneHasNone() {
        lockedTopic(false);
        when(request.lessonOpen(any(LessonSummary.class), any())).thenReturn(true);
        assertEquals("NONE", useCase.execute(user, topic).testStatus());

        lockedTopic(true);
        assertEquals("LOCKED", useCase.execute(user, topic).testStatus());
    }
}
