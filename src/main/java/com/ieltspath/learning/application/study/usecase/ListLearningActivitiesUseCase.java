package com.ieltspath.learning.application.study.usecase;

import com.ieltspath.learning.application.ApplicationSupport;
import com.ieltspath.learning.application.shared.query.PageQuery;
import com.ieltspath.learning.application.shared.result.PageResult;
import com.ieltspath.learning.application.study.result.LearningActivityResult;
import com.ieltspath.learning.domain.study.repository.LearningActivityRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ListLearningActivitiesUseCase {
    private final LearningActivityRepository repository;

    @Transactional(readOnly = true)
    public PageResult<LearningActivityResult> execute(UUID userId, PageQuery query) {
        return ApplicationSupport.page(repository.findByUserId(userId, query.page(), query.size()), query)
                .map(LearningActivityResult::from);
    }
}
