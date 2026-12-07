package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.practice.service.PracticeAccess;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A free attempt takes essays only for the open prompt of a Writing review, and files them under that review's lesson. */
class SubmitPracticeEssayReviewAttemptTest {
    private static final UUID USER = UUID.randomUUID(), ATTEMPT = UUID.randomUUID(), LESSON = UUID.randomUUID();
    private static final UUID PACKAGE = UUID.randomUUID(), VERSION = UUID.randomUUID(), QUESTION = UUID.randomUUID();
    private static final UUID POINT = UUID.randomUUID();

    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final PracticeAccess access = mock(PracticeAccess.class);
    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final EssaySubmissionFlow flow = mock(EssaySubmissionFlow.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private SubmitPracticeEssayUseCase useCase;
    private LearningContentClient.Item item;

    @BeforeEach
    void setUp() {
        useCase = new SubmitPracticeEssayUseCase(attempts, content, access, mock(LearnerLock.class), essays, flow,
                mock(PlatformTransactionManager.class), mock(WritingSubmissionViewAssembler.class),
                mock(HumanReviewRequestRepository.class), reviews);
        item = new LearningContentClient.Item(QUESTION, 1, "Write one sentence about your day.", null,
                Map.of("type", "ESSAY", "task", "SHORT", "minWords", 5, "maxWords", 30), null, null, BigDecimal.ONE,
                List.of(), null, List.of(), UUID.randomUUID());
        when(flow.validate(any(), any())).thenReturn(12);
        when(essays.findByRequestId(any())).thenReturn(Optional.empty());
        when(attempts.findOwned(USER, ATTEMPT)).thenReturn(Optional.of(PracticeAttempt.startFree(ATTEMPT, USER, POINT,
                Set.of(LearningSkill.WRITING), PACKAGE, VERSION, Instant.now())));
        when(content.getPackageVersion(VERSION)).thenReturn(new LearningContentClient.PackageVersion(VERSION, PACKAGE,
                "PRACTICE_SET", null, Map.of(), List.of(new LearningContentClient.Section(UUID.randomUUID(), "Write",
                "WRITING", "", 1, null, List.of(item)))));
        when(essays.save(any())).thenReturn(true);
    }

    @Test
    void theOpenPromptOfAWritingReviewTakesAnEssayFiledUnderTheReviewsLessonWithNoLessonAccessCheck() {
        when(reviews.lessonOfOpenWritingSet(USER, PACKAGE)).thenReturn(Optional.of(LESSON));

        useCase.execute(USER, ATTEMPT, QUESTION, UUID.randomUUID(), "I have a dog and I walk it every day.");

        ArgumentCaptor<WritingSubmission> saved = ArgumentCaptor.forClass(WritingSubmission.class);
        verify(essays).save(saved.capture());
        assertEquals(LESSON, saved.getValue().lessonId());
        assertEquals(ATTEMPT, saved.getValue().practiceAttemptId());
        verify(access, never()).require(any(UUID.class), any(UUID.class));
    }

    @Test
    void aFreeAttemptWithNoOpenWritingReviewSetStillRefusesEssays() {
        when(reviews.lessonOfOpenWritingSet(USER, PACKAGE)).thenReturn(Optional.empty());

        var refused = assertThrows(LearningRequestException.class,
                () -> useCase.execute(USER, ATTEMPT, QUESTION, UUID.randomUUID(), "I have a dog and I walk it every day."));

        assertEquals(409, refused.getStatus());
        assertEquals("FREE_PRACTICE_ESSAY_UNSUPPORTED", refused.getCode());
        verify(essays, never()).save(any());
    }
}
