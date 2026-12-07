package com.ieltspath.learning.domain.curriculum.aggregate;

import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A writing block that finished a lesson can be taken back; nothing else ever un-passes or un-completes. */
class LessonProgressRevocationTest {
    private final UUID user = UUID.randomUUID(), lesson = UUID.randomUUID(), topic = UUID.randomUUID();
    private final UUID block = UUID.randomUUID(), other = UUID.randomUUID();

    private LessonProgress progress() {
        return LessonProgress.start(user, lesson, topic, 1, List.of());
    }

    @Test
    void aPassedBlockIsTakenBackOnceAndAnUnknownBlockChangesNothing() {
        LessonProgress progress = progress();
        progress.passBlock(block);
        progress.passBlock(other);

        assertTrue(progress.unpassBlock(block));
        assertFalse(progress.unpassBlock(block));
        assertFalse(progress.unpassBlock(UUID.randomUUID()));

        assertEquals(Set.of(other), progress.passedBlockIds());
    }

    @Test
    void aCompletionIsTakenBackOnceAndCanBeEarnedAgain() {
        LessonProgress progress = progress();
        assertFalse(progress.uncomplete(), "a lesson that was never completed has nothing to take back");
        assertTrue(progress.complete(Instant.parse("2026-12-07T01:00:00Z")));

        assertTrue(progress.uncomplete());
        assertFalse(progress.isCompleted());
        assertNull(progress.completedAt());
        assertFalse(progress.uncomplete());

        assertTrue(progress.complete(Instant.parse("2026-12-07T02:00:00Z")));
        assertEquals(Instant.parse("2026-12-07T02:00:00Z"), progress.completedAt());
    }

    @Test
    void aTopicPassedOnlyThroughItsLessonsLosesThePassButATopicWithATestKeepsIt() {
        UUID noTest = UUID.randomUUID(), withTest = UUID.randomUUID(), tested = UUID.randomUUID();
        Instant passed = Instant.parse("2026-12-07T01:00:00Z");
        LearnerCurriculum curriculum = LearnerCurriculum.restore(user, List.of(
                new TopicProgress(noTest, 1, passed, LearningSkill.WRITING, false),
                new TopicProgress(withTest, 2, passed, LearningSkill.WRITING, true),
                TopicProgress.withSkills(tested, null, 3, passed, Set.of(LearningSkill.WRITING), false, passed, 80.0)));

        assertTrue(curriculum.revokePass(noTest));
        assertNull(curriculum.topic(noTest).orElseThrow().passedAt());
        assertFalse(curriculum.revokePass(noTest), "already revoked");
        assertFalse(curriculum.revokePass(withTest));
        assertFalse(curriculum.revokePass(tested));
        assertFalse(curriculum.revokePass(UUID.randomUUID()));
        assertEquals(passed, curriculum.topic(withTest).orElseThrow().passedAt());
        assertEquals(passed, curriculum.topic(tested).orElseThrow().passedAt());
    }
}
