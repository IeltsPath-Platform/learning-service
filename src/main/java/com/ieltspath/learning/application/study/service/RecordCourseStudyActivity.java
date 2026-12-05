package com.ieltspath.learning.application.study.service;

import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.study.aggregate.CourseStudyActivity;
import com.ieltspath.learning.domain.study.repository.CourseStudyActivityRepository;
import org.springframework.stereotype.Component;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Component
public class RecordCourseStudyActivity {
    private final CourseStudyActivityRepository activities;
    private final LearnerCurriculumRepository curricula;
    private final Clock clock;
    public RecordCourseStudyActivity(CourseStudyActivityRepository activities, LearnerCurriculumRepository curricula, Clock clock) {
        this.activities = activities;
        this.curricula = curricula;
        this.clock = clock;
    }

    /** Caller holds the learner lock, after authorization and before the first progress row is inserted. */
    public void record(UUID userId, UUID topicId) {
        UUID courseId = curricula.find(userId).topic(topicId).map(topic -> topic.courseId()).orElse(null);
        if (courseId == null) return;
        Instant now = clock.instant();
        var activity = activities.find(userId, courseId)
                .map(current -> current.studiedAt(now))
                .orElseGet(() -> CourseStudyActivity.start(userId, courseId, now, activities.hasLegacyStudy(userId, courseId)));
        activities.save(activity);
    }
}
