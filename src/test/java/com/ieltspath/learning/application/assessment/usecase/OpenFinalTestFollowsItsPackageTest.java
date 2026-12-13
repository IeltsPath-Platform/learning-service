package com.ieltspath.learning.application.assessment.usecase;

import com.ieltspath.learning.application.curriculum.result.TopicResult;
import com.ieltspath.learning.application.curriculum.service.CourseMilestones;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.TestPackage;
import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.shared.port.TestPackageContent;
import com.ieltspath.learning.domain.assessment.aggregate.CourseTestAssignment;
import com.ieltspath.learning.domain.assessment.aggregate.TopicTestAssignment;
import com.ieltspath.learning.domain.assessment.repository.CourseOutcomeRepository;
import com.ieltspath.learning.domain.assessment.repository.CourseTestAssignmentRepository;
import com.ieltspath.learning.domain.assessment.repository.TopicTestAssignmentRepository;
import com.ieltspath.learning.domain.curriculum.aggregate.LearnerCurriculum;
import com.ieltspath.learning.domain.curriculum.aggregate.LessonProgress;
import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.curriculum.repository.CourseProgressRepository;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A learner's unused final-test code stays startable after its package is published again or withdrawn. */
class OpenFinalTestFollowsItsPackageTest {
    private final UUID userId = UUID.randomUUID();
    private final UUID scopeId = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID();
    private final UUID heldVersionId = UUID.randomUUID();

    private final TestPackageContent content = mock(TestPackageContent.class);
    private final TopicTestAssignmentRepository topicAssignments = mock(TopicTestAssignmentRepository.class);
    private final CourseTestAssignmentRepository courseAssignments = mock(CourseTestAssignmentRepository.class);

    @Test
    void republishedTopicPackageMovesTheOpenCodeToTheNewVersion() {
        var open = openTopicCode();
        UUID publishedNow = UUID.randomUUID();
        when(content.getTopicTestPackages(scopeId)).thenReturn(List.of(new TestPackage(packageId, publishedNow, "TT-1")));

        var result = topicUseCase().execute(userId, scopeId);

        assertThat(result.assignmentId()).isEqualTo(open.id());
        assertThat(result.packageVersionId()).isEqualTo(publishedNow);
        verify(topicAssignments).repoint(open);
        verify(topicAssignments, never()).save(any());
    }

    @Test
    void unchangedTopicPackageKeepsTheOpenCodeAsItIs() {
        openTopicCode();
        when(content.getTopicTestPackages(scopeId)).thenReturn(List.of(new TestPackage(packageId, heldVersionId, "TT-1")));

        var result = topicUseCase().execute(userId, scopeId);

        assertThat(result.packageVersionId()).isEqualTo(heldVersionId);
        verify(topicAssignments, never()).repoint(any());
    }

    @Test
    void withdrawnTopicPackageMovesTheOpenCodeToAPublishedOne() {
        var open = openTopicCode();
        UUID otherPackage = UUID.randomUUID();
        UUID otherVersion = UUID.randomUUID();
        when(content.getTopicTestPackages(scopeId))
                .thenReturn(List.of(new TestPackage(otherPackage, otherVersion, "TT-2")));

        var result = topicUseCase().execute(userId, scopeId);

        assertThat(result.assignmentId()).isEqualTo(open.id());
        assertThat(result.packageId()).isEqualTo(otherPackage);
        assertThat(result.packageVersionId()).isEqualTo(otherVersion);
        verify(topicAssignments).repoint(open);
    }

    @Test
    void openTopicCodeIsKeptWhileNoPackageIsPublished() {
        openTopicCode();
        when(content.getTopicTestPackages(scopeId)).thenReturn(List.of());

        assertThatThrownBy(() -> topicUseCase().execute(userId, scopeId))
                .isInstanceOf(LearningRequestException.class)
                .hasMessageContaining("Hiện chưa có đề kiểm tra chủ đề");
        verify(topicAssignments, never()).repoint(any());
    }

    @Test
    void republishedCoursePackageMovesTheOpenCodeToTheNewVersion() {
        var open = CourseTestAssignment.assign(UUID.randomUUID(), userId, scopeId, packageId, heldVersionId);
        when(courseAssignments.findOpen(userId, scopeId)).thenReturn(Optional.of(open));
        UUID publishedNow = UUID.randomUUID();
        when(content.getCourseTestPackages(scopeId)).thenReturn(List.of(new TestPackage(packageId, publishedNow, "CT-1")));

        var result = courseUseCase().execute(userId, scopeId);

        assertThat(result.assignmentId()).isEqualTo(open.id());
        assertThat(result.packageVersionId()).isEqualTo(publishedNow);
        verify(courseAssignments).repoint(open);
        verify(courseAssignments, never()).save(any());
    }

    @Test
    void usedCodeCannotBeMoved() {
        var used = TopicTestAssignment.assign(UUID.randomUUID(), userId, scopeId, packageId, heldVersionId);
        used.consume(UUID.randomUUID(), BigDecimal.TEN);

        assertThatThrownBy(() -> used.repoint(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(IllegalStateException.class);
    }

    private TopicTestAssignment openTopicCode() {
        var open = TopicTestAssignment.assign(UUID.randomUUID(), userId, scopeId, packageId, heldVersionId);
        when(topicAssignments.findOpen(userId, scopeId)).thenReturn(Optional.of(open));
        return open;
    }

    /** A learner who has passed every gate of the topic test. */
    private AssignTopicTestUseCase topicUseCase() {
        UUID lessonId = UUID.randomUUID();
        var lesson = mock(LearningContentClient.LessonSummary.class);
        when(lesson.lessonId()).thenReturn(lessonId);
        var curriculumContent = mock(CurriculumContent.class);
        when(curriculumContent.getTopicLessons(scopeId)).thenReturn(List.of(lesson));

        var topic = mock(TopicProgress.class);
        when(topic.skills()).thenReturn(Set.of(LearningSkill.READING));
        when(topic.hasTopicTest()).thenReturn(true);
        var curriculum = mock(LearnerCurriculum.class);
        when(curriculum.topic(scopeId)).thenReturn(Optional.of(topic));
        when(curriculum.status(scopeId)).thenReturn(TopicStatus.IN_PROGRESS);
        var curricula = mock(LearnerCurriculumRepository.class);
        when(curricula.find(userId)).thenReturn(curriculum);

        var progress = mock(LessonProgress.class);
        when(progress.isCompleted()).thenReturn(true);
        var lessons = mock(LessonProgressRepository.class);
        when(lessons.findByTopic(userId, scopeId)).thenReturn(Map.of(lessonId, progress));

        var practice = mock(PracticeProgress.class);
        var cleared = mock(com.ieltspath.learning.domain.practice.service.PracticeClearance.Clearance.class);
        when(practice.forTopic(any(), any(), any(), any()))
                .thenReturn(new PracticeProgress.TopicState(Map.of(lessonId, cleared), List.of()));

        return new AssignTopicTestUseCase(curriculumContent, mock(PracticeContent.class), content,
                mock(LearnerLock.class), curricula, lessons, topicAssignments,
                mock(RefreshLearningTopicsUseCase.class), practice, mock(PlatformTransactionManager.class));
    }

    /** A learner who has taken every topic test of the course. */
    private AssignCourseTestUseCase courseUseCase() {
        var refresh = mock(RefreshLearningTopicsUseCase.class);
        var course = new TopicResult.Course(scopeId, "C-1", "Khóa 1", BigDecimal.valueOf(5));
        when(refresh.apply(any(), any())).thenReturn(List.of(new TopicResult(UUID.randomUUID(), "T-1", "Chủ đề 1", 1,
                TopicStatus.PASSED, 1, null, LearningSkill.READING, true, course, true)));
        var milestones = mock(CourseMilestones.class);
        when(milestones.isKnown(scopeId)).thenReturn(true);
        return new AssignCourseTestUseCase(mock(LearnerLock.class), refresh, mock(CourseProgressRepository.class),
                courseAssignments, content, mock(CourseOutcomeRepository.class), milestones,
                mock(PlatformTransactionManager.class));
    }
}
