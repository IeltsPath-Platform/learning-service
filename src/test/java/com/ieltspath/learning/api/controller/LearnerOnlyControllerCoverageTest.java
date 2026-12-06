package com.ieltspath.learning.api.controller;

import com.ieltspath.commonsecurity.authorization.LearnerOnly;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import com.ieltspath.learning.api.curriculum.controller.LearnerTreeController;
import com.ieltspath.learning.api.curriculum.controller.LessonLearningController;
import com.ieltspath.learning.api.curriculum.controller.LessonResourceController;
import com.ieltspath.learning.api.gamification.controller.GamificationController;
import com.ieltspath.learning.api.gamification.controller.HeartsController;
import com.ieltspath.learning.api.gamification.controller.StreakController;
import com.ieltspath.learning.api.practice.controller.FreePracticeController;
import com.ieltspath.learning.api.practice.controller.PracticeController;
import com.ieltspath.learning.api.review.controller.ReviewController;
import com.ieltspath.learning.api.staff.controller.AiResultReportController;
import com.ieltspath.learning.api.study.controller.LearningActivityController;
import com.ieltspath.learning.api.study.controller.LearningGoalController;
import com.ieltspath.learning.api.study.controller.StudySessionController;
import com.ieltspath.learning.api.writing.controller.FreeWritingController;
import com.ieltspath.learning.api.writing.controller.WritingController;

class LearnerOnlyControllerCoverageTest {
    @Test
    void everyPlannedLearnerControllerIsRestricted() {
        assertThat(List.of(FreePracticeController.class, FreeWritingController.class, GamificationController.class,
                HeartsController.class, LearnerTreeController.class, LearningActivityController.class,
                LearningGoalController.class, LessonLearningController.class, LessonResourceController.class,
                PracticeController.class, ReviewController.class, StreakController.class, StudySessionController.class,
                WritingController.class, AiResultReportController.class))
                .allSatisfy(controller -> assertThat(controller.isAnnotationPresent(LearnerOnly.class))
                        .as("%s should require CUSTOMER", controller.getSimpleName()).isTrue());
    }
}
