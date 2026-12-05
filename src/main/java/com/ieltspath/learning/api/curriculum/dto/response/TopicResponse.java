package com.ieltspath.learning.api.curriculum.dto.response;

import com.ieltspath.learning.application.curriculum.result.TopicResult;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.List;
import java.util.UUID;

/** {@code accessLevel}: {@code FREE}, or {@code PREMIUM} when the topic needs a paid plan to be learned. */
public record TopicResponse(UUID topicId, String code, String name, int sequenceOrder,
                            String status, int completedLessonCount, String accessLevel,
                            LearningSkill skill, boolean hasTopicTest, TopicResult.Course course,
                            List<LearningSkill> skills, int totalLessonCount, String description) {
    public TopicResponse(UUID topicId, String code, String name, int sequenceOrder,
                         String status, int completedLessonCount, String accessLevel,
                         LearningSkill skill, boolean hasTopicTest, TopicResult.Course course,
                         List<LearningSkill> skills, int totalLessonCount) {
        this(topicId, code, name, sequenceOrder, status, completedLessonCount, accessLevel, skill, hasTopicTest,
                course, skills, totalLessonCount, null);
    }

    public static TopicResponse from(TopicResult result) {
        return new TopicResponse(result.topicId(), result.code(), result.name(), result.sequenceOrder(),
                result.status().name(), result.completedLessonCount(),
                result.requiredFeatureKey() == null ? "FREE" : "PREMIUM", result.skill(), result.hasTopicTest(),
                result.course(), result.skills().stream().sorted().toList(), result.totalLessonCount(),
                result.description());
    }
}
