package com.ieltspath.learning.domain.study.repository;

import com.ieltspath.learning.domain.shared.vo.OwnedPage;
import com.ieltspath.learning.domain.study.aggregate.LearningActivity;

import java.util.Optional;
import java.util.UUID;

public interface LearningActivityRepository {
    LearningActivity save(LearningActivity activity);

    OwnedPage<LearningActivity> findByUserId(UUID userId, int page, int size);

    Optional<LearningActivity> findByIdAndUserId(UUID id, UUID userId);

    void delete(LearningActivity activity);
}
