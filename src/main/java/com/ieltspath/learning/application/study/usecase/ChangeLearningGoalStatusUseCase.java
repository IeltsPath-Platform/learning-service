package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.application.study.command.ChangeLearningGoalStatusCommand;
import com.ieltspath.learning.application.study.result.LearningGoalResult;
import com.ieltspath.learning.domain.study.aggregate.LearningGoal;
import com.ieltspath.learning.domain.study.exception.LearningGoalConflictException;
import com.ieltspath.learning.domain.study.exception.LearningGoalNotFoundException;
import com.ieltspath.learning.domain.study.repository.LearningGoalRepository;
import com.ieltspath.learning.domain.study.vo.GoalStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.ZoneId;

@Service
@RequiredArgsConstructor
public class ChangeLearningGoalStatusUseCase {
    private final LearningGoalRepository learningGoalRepository;
    private final ScheduleStudyGoalUseCase studyGoals;
    private final TransactionTemplate transactions;

    public LearningGoalResult execute(ChangeLearningGoalStatusCommand command) {
        ZoneId zone = studyGoals.zoneOf(command.userId());
        try {
            return transactions.execute(status -> change(command, zone));
        } catch (DataIntegrityViolationException exception) {
            throw new LearningGoalConflictException("Bạn đã có một mục tiêu học tập đang hoạt động.");
        }
    }

    private LearningGoalResult change(ChangeLearningGoalStatusCommand command, ZoneId zone) {
        studyGoals.lock(command.userId());
        LearningGoal goal = learningGoalRepository.findById(command.goalId())
                .orElseThrow(() -> new LearningGoalNotFoundException("Không tìm thấy mục tiêu học tập với id: " + command.goalId()));

        if (!goal.getUserId().equals(command.userId())) {
            throw new AccessDeniedException("Bạn không có quyền chỉnh sửa mục tiêu học tập này");
        }

        if (command.status() == null || command.status().isBlank()) {
            throw new IllegalArgumentException("Trạng thái mục tiêu không được để trống");
        }

        GoalStatus targetStatus;
        try {
            targetStatus = GoalStatus.valueOf(command.status().trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Trạng thái không hợp lệ: " + command.status());
        }

        switch (targetStatus) {
            case ACHIEVED -> goal.complete();
            case ABANDONED -> goal.abandon();
            case PAUSED -> goal.pause();
            case ACTIVE -> {
                learningGoalRepository.findActiveByUserId(goal.getUserId())
                        .filter(other -> !other.getId().equals(goal.getId()))
                        .ifPresent(other -> {
                            other.pause();
                            learningGoalRepository.save(other);
                        });
                goal.resume();
            }
        }

        LearningGoal saved = learningGoalRepository.save(goal);
        studyGoals.execute(learningGoalRepository.findActiveByUserId(goal.getUserId()).orElse(saved), zone);
        return toResult(saved);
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

