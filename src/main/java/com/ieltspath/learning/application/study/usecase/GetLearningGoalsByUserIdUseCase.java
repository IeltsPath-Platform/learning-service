package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.application.study.result.LearningGoalResult;
import com.ieltspath.learning.domain.study.aggregate.LearningGoal;
import com.ieltspath.learning.domain.study.repository.LearningGoalRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GetLearningGoalsByUserIdUseCase {
    private final LearningGoalRepository learningGoalRepository;

    @Transactional(readOnly = true)
    public List<LearningGoalResult> execute(UUID userId) {
        return learningGoalRepository.findByUserId(userId).stream()
                .map(this::toResult)
                .toList();
    }

    private LearningGoalResult toResult(LearningGoal goal) {
        return new LearningGoalResult(
                goal.getId(),
                goal.getUserId(),
                goal.getTargetBand(),
                goal.getExamDate(),
                goal.getAvailableMinutesPerDay(),
                goal.getStatus().name(),
                goal.getStartedAt(),
                goal.getEndedAt(),
                goal.getCreatedAt(),
                goal.getUpdatedAt()
        );
    }
}

