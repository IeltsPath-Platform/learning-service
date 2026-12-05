package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewListEntry;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class ListReviewsUseCase {
    private final ReviewItemRepository reviews;

    public ListReviewsUseCase(ReviewItemRepository reviews) { this.reviews = reviews; }

    @Transactional(readOnly = true)
    public List<ReviewListEntry> execute(UUID userId, ReviewStatus status, LearningSkill skill, int limit) {
        return reviews.list(userId, status, skill, limit);
    }
}
