package com.ieltspath.learning.application.writing.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.writing.port.HumanReviewClient;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.HumanReviewOutcomeRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** A short writing answer goes to an examiner with its checklist and no rubric; other tasks keep their rubric. */
class HumanReviewShortWritingTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID EXAMINER = UUID.randomUUID();

    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final HumanReviewRequestRepository requests = mock(HumanReviewRequestRepository.class);
    private final HumanReviewClient client = mock(HumanReviewClient.class);
    private final GradingContent content = mock(GradingContent.class);
    private final HumanReviewOutcomeRepository outcomes = mock(HumanReviewOutcomeRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final HumanReviewUseCase useCase = new HumanReviewUseCase(essays, requests, client, content, outcomes,
            new ObjectMapper(), mock(RevokeExaminerReviewUseCase.class), attempts,
            mock(com.ieltspath.learning.application.shared.port.TopicCatalog.class),
            mock(com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.class));

    private static EssayPrompt prompt(String task, List<EssayPrompt.ChecklistItem> checklist) {
        return new EssayPrompt(UUID.randomUUID(), "Describe the chart.", task, 20, null, null, null, List.of(),
                List.of(), UUID.randomUUID(), "PARAGRAPH", 80, checklist);
    }

    private static List<EssayPrompt.ChecklistItem> items() {
        return List.of(new EssayPrompt.ChecklistItem("OV_TREND", UUID.randomUUID(), "States the overall trend"),
                new EssayPrompt.ChecklistItem("DATA_FIG", UUID.randomUUID(), "Quotes a figure"));
    }

    private WritingSubmission awaitingExaminer(EssayPrompt prompt) {
        WritingSubmission essay = WritingSubmission.startLessonForExaminer(UUID.randomUUID(), USER, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "An essay", 30, prompt, Instant.now());
        when(essays.findOwned(essay.id(), USER)).thenReturn(Optional.of(essay));
        when(requests.findReviewId(essay.id())).thenReturn(Optional.empty());
        when(client.consumeCredit(essay.id())).thenReturn(new HumanReviewClient.CreditCharge(2, true));
        when(requests.insert(any(), any(), any())).thenReturn(true);
        return essay;
    }

    @Test
    void aShortAnswerIsSentWithItsChecklistAndWithoutARubricWithoutAskingContentForOne() {
        WritingSubmission essay = awaitingExaminer(prompt("SHORT", items()));
        UUID review = UUID.randomUUID();
        when(client.createReview(any())).thenReturn(review);

        assertEquals(review, useCase.request(USER, essay.id(), EXAMINER));

        var sent = ArgumentCaptor.forClass(HumanReviewClient.CreateReview.class);
        verify(client).createReview(sent.capture());
        assertEquals("SHORT", sent.getValue().task());
        assertNull(sent.getValue().rubricCode());
        assertNull(sent.getValue().rubricVersion());
        assertEquals(List.of(new HumanReviewClient.ChecklistItem("OV_TREND", "States the overall trend"),
                new HumanReviewClient.ChecklistItem("DATA_FIG", "Quotes a figure")), sent.getValue().checklist());
        assertEquals(EXAMINER, sent.getValue().examinerId());
        verifyNoInteractions(content);
    }

    @Test
    void theEssayOfAWritingReviewIsAiOnlyAndNoCreditIsSpent() {
        UUID point = UUID.randomUUID();
        PracticeAttempt reviewAttempt = PracticeAttempt.startFree(UUID.randomUUID(), USER, point,
                java.util.Set.of(LearningSkill.WRITING), UUID.randomUUID(), UUID.randomUUID(), Instant.now());
        when(attempts.findOwned(USER, reviewAttempt.id())).thenReturn(Optional.of(reviewAttempt));
        WritingSubmission essay = WritingSubmission.startPractice(UUID.randomUUID(), USER, UUID.randomUUID(),
                reviewAttempt.id(), UUID.randomUUID(), "An essay", 30, prompt("SHORT", items()), 0, Instant.now());
        when(essays.findOwned(essay.id(), USER)).thenReturn(Optional.of(essay));
        when(requests.findReviewId(essay.id())).thenReturn(Optional.empty());

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.request(USER, essay.id(), EXAMINER));

        assertEquals(409, refused.getStatus());
        assertEquals("REVIEW_ESSAY_AI_ONLY", refused.getCode());
        verify(client, never()).consumeCredit(any());
        verify(client, never()).createReview(any());
    }

    @Test
    void aShortAnswerWithoutAChecklistCannotBeReviewedAndNothingIsSpent() {
        WritingSubmission essay = awaitingExaminer(prompt("SHORT", List.of()));

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.request(USER, essay.id(), EXAMINER));

        assertEquals(409, refused.getStatus());
        assertEquals("NOT_REVIEWABLE", refused.getCode());
        verify(client, never()).consumeCredit(any());
        verify(client, never()).createReview(any());
        verifyNoInteractions(content);
    }

    @Test
    void anEssayOfAnotherTaskStillSendsItsRubricAndNoChecklist() {
        WritingSubmission essay = awaitingExaminer(prompt("TASK_2", List.of()));
        when(content.getActiveRubric("TASK_2")).thenReturn(
                new LearningContentClient.Rubric("IELTS_WRITING_TASK_2", "TASK_2", 3, "note", List.of(), List.of()));
        when(client.createReview(any())).thenReturn(UUID.randomUUID());

        useCase.request(USER, essay.id(), EXAMINER);

        var sent = ArgumentCaptor.forClass(HumanReviewClient.CreateReview.class);
        verify(client).createReview(sent.capture());
        assertEquals("IELTS_WRITING_TASK_2", sent.getValue().rubricCode());
        assertEquals(3, sent.getValue().rubricVersion());
        assertEquals(List.of(), sent.getValue().checklist());
    }

    @Test
    void theWordingOfEachChecklistItemComesFromThePromptKeptWithTheEssay() {
        WritingSubmission essay = awaitingExaminer(prompt("SHORT", items()));

        var wording = useCase.checklistCriteria(USER, essay.id());

        assertEquals(java.util.Map.of("OV_TREND", "States the overall trend", "DATA_FIG", "Quotes a figure"), wording);
        verify(client, never()).fetchReview(any(), any());
        verifyNoInteractions(content);
    }

    @Test
    void anEssayWithoutAChecklistHasNoWording() {
        WritingSubmission essay = awaitingExaminer(prompt("TASK_2", List.of()));

        assertEquals(java.util.Map.of(), useCase.checklistCriteria(USER, essay.id()));
    }

    @Test
    void theWordingOfAnEssayOfAnotherLearnerIsNotFound() {
        UUID essay = UUID.randomUUID();
        when(essays.findOwned(essay, USER)).thenReturn(Optional.empty());

        LearningRequestException notFound = assertThrows(LearningRequestException.class,
                () -> useCase.checklistCriteria(USER, essay));

        assertEquals(404, notFound.getStatus());
    }

    @Test
    void anEssayStillBeingGradedByTheAiIsNotReviewable() {
        WritingSubmission essay = WritingSubmission.start(UUID.randomUUID(), USER, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "An essay", 30, prompt("TASK_2", List.of()), 3, Instant.now());
        when(essays.findOwned(essay.id(), USER)).thenReturn(Optional.of(essay));
        when(requests.findReviewId(essay.id())).thenReturn(Optional.empty());

        LearningRequestException notReviewable = assertThrows(LearningRequestException.class,
                () -> useCase.request(USER, essay.id(), EXAMINER));

        assertEquals("NOT_REVIEWABLE", notReviewable.getCode());
    }
}
