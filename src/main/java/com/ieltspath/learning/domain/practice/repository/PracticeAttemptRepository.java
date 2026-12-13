package com.ieltspath.learning.domain.practice.repository;

import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface PracticeAttemptRepository {
    Optional<PracticeAttempt> findOwned(UUID userId, UUID attemptId);
    /** The open attempt of the set for that origin: a lesson and free practice each keep their own. */
    Optional<PracticeAttempt> findOpen(UUID userId, UUID packageId,
                                       com.ieltspath.learning.domain.practice.vo.PracticeOrigin origin);
    Optional<PracticeAttempt> findByRequestId(UUID requestId);
    List<PracticeAttempt> findByLessons(UUID userId, Collection<UUID> lessonIds);
    TopicAttempts findForTopic(UUID userId, Collection<UUID> lessonIds, Collection<UUID> packageIds);
    List<PackageSummary> summarizeForLesson(UUID userId, UUID lessonId, Collection<UUID> packageIds);
    Set<UUID> revealedPackageIds(UUID userId);
    Set<UUID> revealedPackageIds(UUID userId, Collection<UUID> packageIds);
    void insert(PracticeAttempt attempt);
    void saveResult(PracticeAttempt attempt);

    /**
     * A submission of a lesson set, passed or not; {@code passedSkills} lists the skills it passed. {@code counted} marks
     * the first submission, the one that is mastery evidence; a later retry is listed too, because reaching the pass
     * mark on it also clears the Practice.
     */
    record FirstPass(UUID lessonId, UUID packageId, boolean passed, Set<LearningSkill> passedSkills, boolean counted) {
        public FirstPass(UUID lessonId, UUID packageId, boolean passed, Set<LearningSkill> passedSkills) {
            this(lessonId, packageId, passed, passedSkills, true);
        }
        public FirstPass(UUID lessonId, UUID packageId) {
            this(lessonId, packageId, true, Set.of(), true);
        }
    }
    record TopicAttempts(List<FirstPass> firstPasses, Set<UUID> revealedPackageIds) {}
    record PackageSummary(UUID packageId, UUID lastAttemptId, boolean open, boolean passed,
                          boolean attempted, Double bestPercent) {}
}
