package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.domain.study.repository.LearningGoalRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * The current target band of many learners, for another service that shows it beside profiles. The current target is
 * the one of the learner's active goal; a paused, achieved or abandoned goal is not current.
 */
@Service
public class GetTargetBandsUseCase {
    private final LearningGoalRepository goals;

    public GetTargetBandsUseCase(LearningGoalRepository goals) {
        this.goals = goals;
    }

    /** Learners without an active goal are left out of the result. */
    @Transactional(readOnly = true)
    public Map<UUID, BigDecimal> execute(Collection<UUID> userIds) {
        if (userIds.isEmpty()) return Map.of();
        return goals.findActiveTargetBands(userIds);
    }
}
