package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.application.study.command.CreateLearningActivityCommand;
import com.ieltspath.learning.application.study.result.LearningActivityResult;
import com.ieltspath.learning.domain.study.aggregate.LearningActivity;
import com.ieltspath.learning.domain.study.repository.LearningActivityRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CreateLearningActivityUseCase {
    private final LearningActivityRepository repository;

    @Transactional
    public LearningActivityResult execute(CreateLearningActivityCommand command) {
        return LearningActivityResult.from(repository.save(LearningActivity.create(
                command.userId(),
                command.activityType(),
                command.sourceType(),
                command.sourceId(),
                command.occurredAt(),
                command.durationSeconds()
        )));
    }
}
