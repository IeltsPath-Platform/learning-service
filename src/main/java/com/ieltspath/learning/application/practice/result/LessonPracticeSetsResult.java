package com.ieltspath.learning.application.practice.result;

import com.ieltspath.learning.domain.practice.vo.PracticePassReason;
import com.ieltspath.learning.domain.practice.vo.PracticeStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.List;
import java.util.UUID;

/** {@code skills} are the lesson's skills; each item lists the skills of its set's questions in enum order. */
public record LessonPracticeSetsResult(UUID lessonId, LearningSkill skill, boolean lessonCompleted,
                                       PracticeStatus practiceStatus, PracticePassReason practicePassReason,
                                       List<Item> items, List<LearningSkill> skills) {
    public record Item(UUID packageId, String code, String title, int questionCount, String accessLevel,
                       String status, Double bestPercent, UUID lastAttemptId, boolean revealed,
                       List<LearningSkill> skills) {}
}
