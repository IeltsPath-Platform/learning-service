package com.ieltspath.learning.domain.study.repository;

import com.ieltspath.learning.domain.study.aggregate.LearningGoal;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface LearningGoalRepository {
    LearningGoal save(LearningGoal goal);
    Optional<LearningGoal> findById(UUID id);
    List<LearningGoal> findByUserId(UUID userId);
    Optional<LearningGoal> findActiveByUserId(UUID userId);

    /** The target band of each listed learner's active goal, read in one query; learners without one are absent. */
    Map<UUID, BigDecimal> findActiveTargetBands(Collection<UUID> userIds);
    void deleteById(UUID id);
}

