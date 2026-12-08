package com.ieltspath.learning.application.shared.port;

import com.ieltspath.learning.application.shared.port.LearningContentClient.PlacementPackage;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PracticeTestMilestone;
import com.ieltspath.learning.application.shared.port.LearningContentClient.TestPackage;

import java.util.List;
import java.util.UUID;

/** The published tests Content offers: topic and course tests, practice test milestones and placement tests. */
public interface TestPackageContent {
    List<TestPackage> getTopicTestPackages(UUID topicId);

    List<TestPackage> getCourseTestPackages(UUID courseId);

    List<PracticeTestMilestone> getPracticeTestMilestones(UUID courseId);

    /** Published placement tests of every pool, each with its pool. A missing pool is not inferred by consumers. */
    default List<PlacementPackage> getPlacementPackages() {
        return List.of();
    }

    /** Published mock exams, each with its current published version. */
    default List<LearningContentClient.MockPackage> getMockPackages() {
        return List.of();
    }
}
