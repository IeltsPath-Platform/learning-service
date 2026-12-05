package com.ieltspath.learning.application.study.service;

import com.ieltspath.learning.domain.curriculum.aggregate.LearnerCurriculum;
import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.study.aggregate.CourseStudyActivity;
import com.ieltspath.learning.domain.study.repository.CourseStudyActivityRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecordCourseStudyActivityTest {
    final UUID user = UUID.randomUUID(), course = UUID.randomUUID(), topic = UUID.randomUUID();
    final CourseStudyActivityRepository activities = mock(CourseStudyActivityRepository.class);
    final LearnerCurriculumRepository curricula = mock(LearnerCurriculumRepository.class);
    final Instant now = Instant.parse("2026-10-15T10:00:00Z");
    final RecordCourseStudyActivity recorder = new RecordCourseStudyActivity(activities, curricula,
            Clock.fixed(now, ZoneOffset.UTC));

    @Test void firstAuthorizedStudyCreatesRealTimestampAndLaterStudyPreservesIt() {
        curriculum();
        recorder.record(user, topic);
        var capture = ArgumentCaptor.forClass(CourseStudyActivity.class);
        verify(activities).save(capture.capture());
        var first = capture.getValue();
        assertThat(first.startedAt()).isEqualTo(now).isEqualTo(first.lastStudiedAt());
        reset(activities);
        when(activities.find(user, course)).thenReturn(Optional.of(first));
        Instant later = now.plusSeconds(60);
        new RecordCourseStudyActivity(activities, curricula, Clock.fixed(later, ZoneOffset.UTC)).record(user, topic);
        verify(activities).save(capture.capture());
        assertThat(capture.getValue().startedAt()).isEqualTo(first.startedAt());
        assertThat(capture.getValue().lastStudiedAt()).isEqualTo(later);
        verify(activities, never()).hasLegacyStudy(any(), any());
    }

    @Test void historicalProgressDoesNotAcquireAnInventedFirstStudyDate() {
        curriculum();
        when(activities.hasLegacyStudy(user, course)).thenReturn(true);
        recorder.record(user, topic);
        var capture = ArgumentCaptor.forClass(CourseStudyActivity.class);
        verify(activities).save(capture.capture());
        assertThat(capture.getValue().startedAt()).isNull();
        assertThat(capture.getValue().lastStudiedAt()).isEqualTo(now);
    }

    @Test void activityCannotMoveBackwardsOrHaveAnInvalidTimeRange() {
        var activity = CourseStudyActivity.start(user, course, now, false);
        assertThat(activity.studiedAt(now.minusSeconds(10)).lastStudiedAt()).isEqualTo(now);
        assertThatThrownBy(() -> new CourseStudyActivity(user, course, now, now.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void curriculum() {
        when(curricula.find(user)).thenReturn(LearnerCurriculum.restore(user,
                List.of(new TopicProgress(topic, course, 1, null, LearningSkill.READING, true))));
    }
}
