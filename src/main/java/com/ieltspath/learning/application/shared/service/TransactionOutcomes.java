package com.ieltspath.learning.application.shared.service;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/** Transaction helpers for use cases that run their rules inside a {@link TransactionTemplate}. */
public final class TransactionOutcomes {
    private TransactionOutcomes() {}

    /**
     * Runs {@code action} in a transaction that commits even when the action refuses the request with a
     * {@link LearningRequestException}: what the gate stored before refusing (for instance a Practice pass it found) is
     * kept, as with {@code @Transactional(noRollbackFor = LearningRequestException.class)}. Any other exception rolls back.
     */
    public static <T> T commitingRequestErrors(TransactionTemplate transaction, Supplier<T> action) {
        Attempt<T> attempt = transaction.execute(status -> {
            try {
                return new Attempt<>(action.get(), null);
            } catch (LearningRequestException refused) {
                return new Attempt<>(null, refused);
            }
        });
        if (attempt.refused() != null) throw attempt.refused();
        return attempt.value();
    }

    private record Attempt<T>(T value, LearningRequestException refused) {}
}
