package com.ieltspath.learning.application.shared.port;

import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonResources;
import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonSummary;
import com.ieltspath.learning.application.shared.port.LearningContentClient.ProgressMetadata;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Topic;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** What Content knows about the course tree: topics, lessons and the lesson's own material. */
public interface CurriculumContent {
    ProgressMetadata progressMetadata(List<UUID> courseIds);

    List<Topic> getTopicSequence();

    /** Ids of the courses open to everyone; their lessons and points are never behind the course paywall. */
    default Set<UUID> getFreeCourseIds() {
        return Set.of();
    }

    default List<Topic> getTopicSequence(boolean includeErrorTraps) {
        return getTopicSequence();
    }

    List<LessonSummary> getTopicLessons(UUID topicId);

    Lesson getLesson(UUID lessonId);

    default LessonSummary getLessonAccessSummary(UUID lessonId) {
        Lesson lesson = getLesson(lessonId);
        return new LessonSummary(lesson.lessonId(), lesson.topicId(), lesson.code(), lesson.title(), lesson.summary(),
                lesson.sortOrder(), lesson.knowledgePointIds(), List.of(), lesson.skills(), null, lesson.courseId(),
                lesson.skill(), lesson.skillPosition());
    }

    default Lesson getLesson(UUID lessonId, boolean signedAudio) {
        return getLesson(lessonId);
    }

    /** A published lesson's Markdown summary and its slide and document links. Callers apply the lesson gate. */
    LessonResources getLessonResources(UUID lessonId);
}
