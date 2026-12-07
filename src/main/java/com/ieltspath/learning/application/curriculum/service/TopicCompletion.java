package com.ieltspath.learning.application.curriculum.service;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.UUID;

@Component
public class TopicCompletion {
    private final CurriculumContent content;
    private final LearnerCurriculumRepository curricula;
    private final LessonProgressRepository lessons;
    private final Clock clock = Clock.systemUTC();

    public TopicCompletion(CurriculumContent content, LearnerCurriculumRepository curricula,
                           LessonProgressRepository lessons) {
        this.content = content;
        this.curricula = curricula;
        this.lessons = lessons;
    }

    public void onLessonCompleted(UUID userId, UUID topicId) {
        onLessonCompleted(userId, topicId, null);
    }

    /** {@code published} is the topic's lessons read beforehand; when it is null they are read here, only if needed. */
    public void onLessonCompleted(UUID userId, UUID topicId,
                                  java.util.List<LearningContentClient.LessonSummary> published) {
        var curriculum = curricula.find(userId);
        var topic = curriculum.topic(topicId);
        if (topic.isEmpty() || topic.get().hasTopicTest() || topic.get().passedAt() != null) return;
        if (published == null) published = content.getTopicLessons(topicId);
        if (published.isEmpty()) return;
        var progress = lessons.findByTopic(userId, topicId);
        if (published.stream().allMatch(lesson -> LessonAccess.completed(progress.get(lesson.lessonId())))) {
            curriculum.pass(topicId, clock.instant());
            curricula.save(curriculum);
        }
    }

    /** A lesson of the topic was un-completed: a topic passed only through its lessons is no longer passed. */
    public void onLessonRevoked(UUID userId, UUID topicId) {
        if (curricula.find(userId).revokePass(topicId)) curricula.revokePass(userId, topicId);
    }
}
