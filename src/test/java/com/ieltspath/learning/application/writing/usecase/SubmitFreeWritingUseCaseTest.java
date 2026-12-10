package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.writing.service.EssaySubmissionFlow;
import com.ieltspath.learning.application.writing.service.FreeWritingPrompts;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SubmitFreeWritingUseCaseTest {
    private final UUID user = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final UUID question = UUID.randomUUID();
    private final UUID request = UUID.randomUUID();
    private final FreeWritingPrompts prompts = mock(FreeWritingPrompts.class);
    private final LearnerLock lock = mock(LearnerLock.class);
    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final EssaySubmissionFlow flow = mock(EssaySubmissionFlow.class);
    private final WritingSubmissionViewAssembler view = mock(WritingSubmissionViewAssembler.class);
    private final SubmitFreeWritingUseCase useCase = new SubmitFreeWritingUseCase(prompts, lock, essays, flow,
            mock(PlatformTransactionManager.class), view);

    @ParameterizedTest
    @EnumSource(value = WritingSubmissionStatus.class, names = {"GRADING", "GRADED", "PAYMENT_PENDING", "FAILED"})
    void changedEssayIsRejectedBeforeAnyGradingOrPayment(WritingSubmissionStatus status) {
        WritingSubmission stored = stored(status);
        when(essays.findByRequestId(request)).thenReturn(Optional.of(stored));

        assertConflict();

        verifyNoInteractions(prompts, lock, view);
        verify(flow).validate("Changed essay");
        verifyNoMoreInteractions(flow);
        verify(essays, never()).save(any());
        verify(stored, never()).restart(any());
    }

    @ParameterizedTest
    @EnumSource(value = WritingSubmissionStatus.class, names = {"GRADING", "GRADED", "PAYMENT_PENDING", "FAILED"})
    void changedEssayIsAlsoRejectedWhenAnotherRequestCommitsBeforeTheLock(WritingSubmissionStatus status) {
        WritingSubmission stored = stored(status);
        when(essays.findByRequestId(request)).thenReturn(Optional.empty(), Optional.of(stored));
        Item item = mock(Item.class);
        when(item.questionVersionId()).thenReturn(question);
        when(prompts.resolve(version, question)).thenReturn(new FreeWritingPrompts.ResolvedPrompt(item, null));

        assertConflict();

        verify(lock).lock(user);
        verify(essays, never()).save(any());
        verify(essays, never()).findGradingFree(any(), any());
        verify(stored, never()).restart(any());
        verifyNoInteractions(view);
    }

    private WritingSubmission stored(WritingSubmissionStatus status) {
        WritingSubmission stored = mock(WritingSubmission.class, RETURNS_DEEP_STUBS);
        when(stored.userId()).thenReturn(user);
        when(stored.isFree()).thenReturn(true);
        when(stored.prompt().questionVersionId()).thenReturn(question);
        when(stored.essayText()).thenReturn("Original essay");
        when(stored.status()).thenReturn(status);
        return stored;
    }

    private void assertConflict() {
        assertThatThrownBy(() -> useCase.execute(user, version, question, request, "Changed essay"))
                .isInstanceOfSatisfying(LearningRequestException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(409);
                    assertThat(error.getCode()).isEqualTo("REQUEST_CONFLICT");
                });
    }
}
