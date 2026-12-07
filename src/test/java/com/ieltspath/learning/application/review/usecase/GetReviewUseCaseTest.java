package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.mastery.service.FirstAttemptMistakes;
import com.ieltspath.learning.application.practice.service.PracticeProgress;
import com.ieltspath.learning.application.review.result.ReviewResult;
import com.ieltspath.learning.application.review.service.DiagnosticFlow;
import com.ieltspath.learning.application.review.service.DiagnosticPreparation;
import com.ieltspath.learning.application.review.service.ReviewSettings;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.DiagnosticRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GetReviewUseCaseTest {
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final LearnerLock lock = mock(LearnerLock.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final PracticeProgress practice = mock(PracticeProgress.class);
    private final DiagnosticPreparation diagnosticPreparation = mock(DiagnosticPreparation.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final List<String> events = new ArrayList<>();
    private boolean transactionOpen;

    private final UUID user = UUID.randomUUID();
    private final UUID reviewId = UUID.randomUUID();
    private final UUID lessonId = UUID.randomUUID();
    private final UUID knowledgePointId = UUID.randomUUID();
    private final UUID packageId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final GetReviewUseCase useCase = new GetReviewUseCase(content, content, lock, reviews, attempts, practice,
            mock(FirstAttemptMistakes.class), mock(DiagnosticRepository.class), mock(DiagnosticFlow.class), null, null,
            null, diagnosticPreparation, ReviewSettings.defaults(), manager, mock(GetWritingReviewUseCase.class));

    GetReviewUseCaseTest() {
        when(manager.getTransaction(any())).thenAnswer(call -> {
            transactionOpen = true;
            events.add("open");
            return new SimpleTransactionStatus();
        });
        doAnswer(call -> {
            transactionOpen = false;
            events.add("commit");
            return null;
        }).when(manager).commit(any());
        doAnswer(call -> {
            events.add("lesson " + where());
            return null;
        }).when(content).getLesson(lessonId);
    }

    @Test
    void theOpenSetIsReadFromContentWithNoTransactionOpen() {
        ReviewSet open = new ReviewSet(UUID.randomUUID(), packageId, versionId);
        when(reviews.findOwned(user, reviewId)).thenAnswer(call -> Optional.of(review(open)));
        when(content.getPackageVersion(versionId)).thenAnswer(call -> {
            events.add("package version " + where());
            return new PackageVersion(versionId, packageId, "PRACTICE", UUID.randomUUID(), Map.of(), List.of(), null);
        });

        ReviewResult result = useCase.execute(user, reviewId);

        assertNotNull(result.set());
        assertEquals(List.of("lesson outside", "package version outside", "open", "commit"), events);
    }

    @Test
    void everyReadForAnUnassignedSetHappensBeforeTheTransactionThatMarksTheReviewSkipped() {
        when(reviews.findOwned(user, reviewId)).thenAnswer(call -> Optional.of(review(null)));
        when(content.searchPracticeSets(any(), any(), anyInt(), anyInt(), any())).thenAnswer(call -> {
            events.add("search sets " + where());
            return List.of();
        });
        when(content.lessonPracticeSets(lessonId)).thenAnswer(call -> {
            events.add("lesson practice sets " + where());
            return List.of();
        });
        when(diagnosticPreparation.forSources(user, List.of(knowledgePointId))).thenAnswer(call -> {
            events.add("diagnostic data " + where());
            return null;
        });

        ReviewResult result = useCase.execute(user, reviewId);

        assertEquals("SKIPPED", result.reviewStatus());
        assertEquals(List.of("lesson outside", "search sets outside", "lesson practice sets outside",
                "diagnostic data outside", "open", "commit"), events);
        verify(reviews).save(any());
    }

    private String where() {
        return transactionOpen ? "inside the transaction" : "outside";
    }

    private ReviewItem review(ReviewSet open) {
        return ReviewItem.restore(reviewId, user, knowledgePointId, lessonId, ReviewStatus.PENDING, open, 0, null,
                ReviewStage.PRACTICE, null, 0, "PRACTICE", true);
    }
}
