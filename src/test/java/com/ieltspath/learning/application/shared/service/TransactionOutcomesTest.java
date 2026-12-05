package com.ieltspath.learning.application.shared.service;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransactionOutcomesTest {
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final TransactionTemplate transaction = new TransactionTemplate(manager);

    TransactionOutcomesTest() {
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    @Test
    void returnsTheValueAndCommits() {
        assertThat(TransactionOutcomes.commitingRequestErrors(transaction, () -> "done")).isEqualTo("done");

        verify(manager).commit(any(TransactionStatus.class));
    }

    @Test
    void aRefusedRequestStillCommitsWhatTheGateStoredThenThrows() {
        var refused = new LearningRequestException(403, "TEST_LOCKED", "Vui lòng hoàn thành các bài học trước.");

        assertThatThrownBy(() -> TransactionOutcomes.commitingRequestErrors(transaction, () -> { throw refused; }))
                .isSameAs(refused);

        verify(manager).commit(any(TransactionStatus.class));
        verify(manager, never()).rollback(any(TransactionStatus.class));
    }

    @Test
    void anyOtherFailureRollsBack() {
        assertThatThrownBy(() -> TransactionOutcomes.commitingRequestErrors(transaction,
                () -> { throw new IllegalStateException("broken"); }))
                .isInstanceOf(IllegalStateException.class);

        verify(manager).rollback(any(TransactionStatus.class));
        verify(manager, never()).commit(any(TransactionStatus.class));
    }
}
