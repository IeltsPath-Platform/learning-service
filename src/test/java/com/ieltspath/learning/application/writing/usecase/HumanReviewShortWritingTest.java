package com.ieltspath.learning.application.writing.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** An examiner cannot grade a short writing answer yet: asking is refused before anything is spent or sent out. */
class HumanReviewShortWritingTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID EXAMINER = UUID.randomUUID();

    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final HumanReviewRequestRepository requests = mock(HumanReviewRequestRepository.class);
    private final HumanReviewClient client = mock(HumanReviewClient.class);
    private final GradingContent content = mock(GradingContent.class);
    private final HumanReviewOutcomeRepository outcomes = mock(HumanReviewOutcomeRepository.class);
    private final HumanReviewUseCase useCase = new HumanReviewUseCase(essays, requests, client, content, outcomes,
            new ObjectMapper(), mock(RevokeExaminerReviewUseCase.class));

    private static EssayPrompt prompt(String task) {
        return new EssayPrompt(UUID.randomUUID(), "Describe the chart.", task, 20, null, null, null, List.of(),
                List.of(), UUID.randomUUID(), "PARAGRAPH", 80,
                List.of(new EssayPrompt.ChecklistItem("A", UUID.randomUUID(), "Does A")));
    }

    private WritingSubmission stored(String task) {
        WritingSubmission essay = WritingSubmission.start(UUID.randomUUID(), USER, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "An essay", 30, prompt(task), 3, Instant.now());
        when(essays.findOwned(essay.id(), USER)).thenReturn(Optional.of(essay));
        return essay;
    }

    @Test
    void anExaminerReviewOfAShortAnswerIsRefusedWithAClearCodeBeforeAnythingIsSpent() {
        WritingSubmission essay = stored("SHORT");

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.request(USER, essay.id(), EXAMINER));

        assertEquals(409, refused.getStatus());
        assertEquals("EXAMINER_NOT_AVAILABLE_FOR_SHORT", refused.getCode());
        verifyNoInteractions(client, content);
    }

    @Test
    void theGuardIsAlsoUsableOnItsOwnForTheOtherExaminerPaths() {
        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> HumanReviewUseCase.requireExaminerAvailable(prompt("SHORT")));
        assertEquals("EXAMINER_NOT_AVAILABLE_FOR_SHORT", refused.getCode());

        HumanReviewUseCase.requireExaminerAvailable(prompt("TASK_2"));
        HumanReviewUseCase.requireExaminerAvailable(prompt("TASK_1"));
    }

    @Test
    void anEssayOfAnotherTaskIsNotStoppedByTheShortWritingGuard() {
        WritingSubmission essay = stored("TASK_2");
        when(requests.findReviewId(essay.id())).thenReturn(Optional.empty());

        // Past the guard the review needs a graded essay; this one is still being graded.
        LearningRequestException notReviewable = assertThrows(LearningRequestException.class,
                () -> useCase.request(USER, essay.id(), EXAMINER));

        assertEquals("NOT_REVIEWABLE", notReviewable.getCode());
    }
}
