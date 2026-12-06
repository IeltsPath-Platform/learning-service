package com.ieltspath.learning.application.shared.port;

import com.ieltspath.learning.application.shared.port.LearningContentClient.LessonPracticeSet;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PracticeSet;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PracticeTestKeys;
import com.ieltspath.learning.application.shared.port.LearningContentClient.TopicPracticeSets;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Practice sets and the package versions (questions, answer keys) a learner practises or is tested on. */
public interface PracticeContent {
    List<LessonPracticeSet> lessonPracticeSets(UUID lessonId);

    /** Only the sets whose questions are all of {@code skill}; every set when empty. */
    default List<LessonPracticeSet> lessonPracticeSets(UUID lessonId, Optional<LearningSkill> skill) {
        List<LessonPracticeSet> sets = lessonPracticeSets(lessonId);
        return skill.isEmpty() || sets == null ? sets : sets.stream()
                .filter(set -> set.skills().equals(Set.of(skill.get()))).toList();
    }

    TopicPracticeSets topicPracticeSets(UUID topicId);

    Map<UUID, Integer> practiceSetAvailability(List<UUID> knowledgePointIds, List<UUID> excludePackageIds,
                                                int minQuestions);

    /**
     * The practice test (package and part) that package versions and Writing questions belong to, as the catalog knows it.
     * Ids that match no practice test are missing from the answer.
     */
    PracticeTestKeys practiceTestKeys(List<UUID> packageVersionIds, List<UUID> questionVersionIds);

    List<PracticeSet> searchPracticeSets(UUID knowledgePointId, List<UUID> excludePackageIds,
                                       int minQuestions, int limit);

    default List<PracticeSet> searchPracticeSets(UUID knowledgePointId, List<UUID> excludePackageIds,
                                                 int minQuestions, int limit, UUID preferredLessonId) {
        return searchPracticeSets(knowledgePointId, excludePackageIds, minQuestions, limit);
    }

    default List<PracticeSet> searchPracticeSets(UUID knowledgePointId, List<UUID> excludePackageIds,
                                                 int minQuestions, int limit, UUID preferredLessonId,
                                                 String trapErrorCode) {
        return searchPracticeSets(knowledgePointId, excludePackageIds, minQuestions, limit, preferredLessonId);
    }

    PackageVersion getPackageVersion(UUID versionId);

    /**
     * The difficulty tag (EASY, MEDIUM, HARD) of each question version Content knows (at most 500); untagged or unknown
     * versions are absent. Used only to size a reward, never to pick what a learner is given.
     */
    default Map<UUID, String> questionDifficulties(Collection<UUID> questionVersionIds) {
        return Map.of();
    }
}
