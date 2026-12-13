package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.application.study.command.CreateLearningGoalCommand;
import com.ieltspath.learning.application.study.result.LearningGoalResult;
import com.ieltspath.learning.domain.study.aggregate.LearningGoal;
import com.ieltspath.learning.domain.study.exception.LearningGoalConflictException;
import com.ieltspath.learning.domain.study.repository.LearningGoalRepository;
import com.ieltspath.learning.domain.study.vo.GoalStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Service
@RequiredArgsConstructor
public class CreateLearningGoalUseCase {
    private final LearningGoalRepository learningGoalRepository;
    private final ScheduleStudyGoalUseCase studyGoals;
    private final TransactionTemplate transactions;

    public LearningGoalResult execute(CreateLearningGoalCommand command) {
        ZoneId zone = studyGoals.zoneOf(command.userId());
        try {
            return transactions.execute(status -> create(command, zone));
        } catch (DataIntegrityViolationException exception) {
            throw new LearningGoalConflictException("Bạn đã có một mục tiêu học tập đang hoạt động.");
        }
    }

    private LearningGoalResult create(CreateLearningGoalCommand command, ZoneId zone) {
        studyGoals.lock(command.userId());
        // Tự động tạm dừng mục tiêu đang active hiện tại (nếu có)
        // Existing product behavior atomically pauses the current goal before activating its replacement.
        learningGoalRepository.findActiveByUserId(command.userId())
                .ifPresent(existingActiveGoal -> {
                    existingActiveGoal.pause();
                    learningGoalRepository.save(existingActiveGoal);
                });

        // No id: the JPA entity generates it. A preassigned id makes Spring Data merge an entity
        // that does not exist yet, which Hibernate rejects as a stale update.
        LearningGoal newGoal = LearningGoal.builder()
                .userId(command.userId())
                .targetBand(command.targetBand())
                .examDate(command.examDate())
                .availableMinutesPerDay(command.availableMinutesPerDay())
                .status(GoalStatus.ACTIVE)
                .startedAt(LocalDateTime.now())
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();

        newGoal.updateGoal(command.targetBand(), command.examDate(), command.availableMinutesPerDay());

        LearningGoal saved = learningGoalRepository.save(newGoal);
        studyGoals.execute(saved, zone);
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
