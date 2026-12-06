package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.application.ApplicationSupport;
import com.ieltspath.learning.domain.study.repository.LearningActivityRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DeleteLearningActivityUseCase {
    private final LearningActivityRepository repository;

    @Transactional
    public void execute(UUID userId, UUID activityId) {
        repository.delete(ApplicationSupport.required(repository.findByIdAndUserId(activityId, userId)));
    }
}
