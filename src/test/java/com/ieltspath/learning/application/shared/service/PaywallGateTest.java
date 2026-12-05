package com.ieltspath.learning.application.shared.service;

import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.port.AccessClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePoint;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Topic;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.entity.LearnerCourseUnlock;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCourseUnlockRepository;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PaywallGateTest {
    private final AccessClient access = mock(AccessClient.class);
    private final LearnerCourseUnlockRepository unlocks = mock(LearnerCourseUnlockRepository.class);
    private final LessonProgressRepository progress = mock(LessonProgressRepository.class);
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final PaywallGate gate = new PaywallGate(access, unlocks, progress, content);
    private final UUID user = UUID.randomUUID();
    private final UUID course = UUID.randomUUID();
    private final UUID topicId = UUID.randomUUID();

    @Test
    void freeLessonsDoNotNeedAccess() {
        when(unlocks.findActive(user, course)).thenReturn(List.of());
        assertTrue(gate.forLearner(user).lessonOpen(lesson(3), null));
        verify(access, never()).premium();
    }

    @Test
    void aFreeCourseOpensEveryLessonWithoutPurchaseOrPremiumAndHasNoFreePreview() {
        when(unlocks.findActive(user, course)).thenReturn(List.of());
        when(content.getFreeCourseIds()).thenReturn(Set.of(course));
        var request = gate.forLearner(user);
        assertTrue(request.lessonOpen(lesson(4), null));
        assertTrue(request.lessonOpen(lesson(40, LearningSkill.WRITING), null));
        assertFalse(request.freePreview(course, 2));
        verify(access, never()).premium();
        verify(content).getFreeCourseIds();
    }

    @Test
    void aCourseThatIsNotFreeStillHasItsPaywallAndItsFreePreview() {
        when(unlocks.findActive(user, course)).thenReturn(List.of());
        when(content.getFreeCourseIds()).thenReturn(Set.of(UUID.randomUUID()));
        when(access.premium()).thenReturn(false);
        var request = gate.forLearner(user);
        assertFalse(request.lessonOpen(lesson(4), null));
        assertTrue(request.freePreview(course, 2));
    }

    @Test
    void activeSkillUnlockOpensOnlyThatSkillAndDoesNotNeedPremium() {
        when(unlocks.findActive(user, course)).thenReturn(List.of(unlock(LearningSkill.READING)));
        var request = gate.forLearner(user);
        assertTrue(request.lessonOpen(lesson(4), null));
        assertFalse(request.lessonOpen(lesson(4, LearningSkill.WRITING), null));
        verify(access, never()).premium();
    }

    @Test
    void premiumDoesNotOpenPaidLessonsOrCallAccess() {
        when(unlocks.findActive(user, course)).thenReturn(List.of());
        when(access.premium()).thenReturn(true);
        var request = gate.forLearner(user);
        assertFalse(request.lessonOpen(lesson(4), null));
        assertFalse(request.lessonOpen(lesson(5), null));
        verify(access, never()).premium();
    }

    @Test
    void aLessonAlreadyStartedRemainsOpenWithoutPremium() {
        when(unlocks.findActive(user, course)).thenReturn(List.of());

        assertTrue(gate.forLearner(user).lessonOpen(course, 4, Set.of(LearningSkill.READING), true));
        verify(access, never()).premium();
    }

    @Test
    void knowledgePointWithoutLessonOrCourseDoesNotAskAccess() {
        KnowledgePoint point = new KnowledgePoint(UUID.randomUUID(), "KP", "Point", "PROCEDURE", "READING",
                null, true, null, null, null, null, null);
        Topic topic = new Topic(topicId, "TOPIC", "Topic", 1, List.of(point));
        assertTrue(gate.forLearner(user).knowledgePointOpen(topic, point));
        verify(access, never()).premium();
    }

    @Test
    void grandfatheredKnowledgePointOpensDuringAccessOutage() {
        KnowledgePoint point = new KnowledgePoint(UUID.randomUUID(), "KP", "Point", "PROCEDURE", "READING",
                null, true, null, null, null, null, 4);
        var courseInfo = new com.ieltspath.learning.application.shared.port.LearningContentClient.Course(course, "C",
                "Course", BigDecimal.valueOf(6.5), false);
        Topic topic = new Topic(topicId, "TOPIC", "Topic", 1, null, List.of(point), LearningSkill.READING,
                false, courseInfo);
        when(progress.hasGrandfatheredLessonForKnowledgePoint(user, point.id())).thenReturn(true);
        assertTrue(gate.forLearner(user).knowledgePointOpen(topic, point));
        verify(access, never()).premium();
    }

    @Test
    void allKnowledgePointSkillFallsBackToTopicSkillForOwnership() {
        var courseInfo = new com.ieltspath.learning.application.shared.port.LearningContentClient.Course(course, "C",
                "Course", BigDecimal.valueOf(6.5), false);
        Topic topic = new Topic(topicId, "WRITING", "Writing", 1, null, List.of(), LearningSkill.WRITING,
                false, courseInfo);
        KnowledgePoint point = new KnowledgePoint(UUID.randomUUID(), "KP", "Point", "STRATEGY", "ALL",
                null, true, null, null, null, null, 5);

        when(unlocks.findActive(user, course)).thenReturn(List.of(unlock(LearningSkill.WRITING)));
        assertTrue(gate.forLearner(user).knowledgePointOpen(topic, point, false));

        when(unlocks.findActive(user, course)).thenReturn(List.of(unlock(LearningSkill.READING)));
        when(access.premium()).thenReturn(false);
        assertFalse(gate.forLearner(user).knowledgePointOpen(topic, point, false));
    }

    @Test
    void explicitKnowledgePointSkillTakesPrecedenceOverTopicSkill() {
        var courseInfo = new com.ieltspath.learning.application.shared.port.LearningContentClient.Course(course, "C",
                "Course", BigDecimal.valueOf(6.5), false);
        Topic topic = new Topic(topicId, "WRITING", "Writing", 1, null, List.of(), LearningSkill.WRITING,
                false, courseInfo);
        KnowledgePoint point = new KnowledgePoint(UUID.randomUUID(), "KP", "Point", "STRATEGY", "READING",
                null, true, null, null, null, null, 5);

        when(unlocks.findActive(user, course)).thenReturn(List.of(unlock(LearningSkill.READING)));
        assertTrue(gate.forLearner(user).knowledgePointOpen(topic, point, false));

        when(unlocks.findActive(user, course)).thenReturn(List.of(unlock(LearningSkill.WRITING)));
        when(access.premium()).thenReturn(false);
        assertFalse(gate.forLearner(user).knowledgePointOpen(topic, point, false));
    }

    @Test
    void pendingAndCancelledRowsNeverUnlock() {
        var pending = new LearnerCourseUnlock(UUID.randomUUID(), user, course, LearningSkill.READING, 50,
                UUID.randomUUID(), LearnerCourseUnlock.Status.PENDING, null);
        when(unlocks.findActive(user, course)).thenReturn(List.of(pending));
        when(access.premium()).thenReturn(false);
        assertEquals("PAYWALL", assertThrows(LearningGateException.class, () -> gate.forLearner(user)
                .requireLessonOpen(lesson(4), null, Set.of(LearningSkill.READING))).getCode());
    }

    private Lesson lesson(int position) { return lesson(position, LearningSkill.READING); }

    private Lesson lesson(int position, LearningSkill skill) {
        return new Lesson(UUID.randomUUID(), topicId, "L", "Lesson", null, position, List.of(), List.of(), skill,
                Set.of(skill), course, position);
    }

    private LearnerCourseUnlock unlock(LearningSkill skill) {
        return new LearnerCourseUnlock(UUID.randomUUID(), user, course, skill, 50, UUID.randomUUID(),
                LearnerCourseUnlock.Status.ACTIVE, UUID.randomUUID());
    }
}
