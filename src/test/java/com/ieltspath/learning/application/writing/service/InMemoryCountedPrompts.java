package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.domain.writing.repository.WritingCountedPromptRepository;
import com.ieltspath.learning.domain.writing.vo.CountedPrompt;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Keeps the counted prompts in memory with the same claim, find and release semantics as the table. */
public final class InMemoryCountedPrompts implements WritingCountedPromptRepository {
    private record Key(UUID userId, UUID questionId) { }

    private final Map<Key, CountedPrompt> rows = new HashMap<>();

    /** A counting service over a fresh store. */
    public static WritingMasteryCounting counting() {
        return new WritingMasteryCounting(new InMemoryCountedPrompts());
    }

    /** A counting service over {@code store}, so a test can also read or seed the store. */
    public static WritingMasteryCounting countingOver(InMemoryCountedPrompts store) {
        return new WritingMasteryCounting(store);
    }

    @Override
    public boolean claim(UUID userId, UUID questionId, CountedPrompt.Source source, UUID submissionRef,
                         Instant countedAt) {
        CountedPrompt held = rows.putIfAbsent(new Key(userId, questionId),
                new CountedPrompt(questionId, source, submissionRef, countedAt));
        return held == null || held.submissionRef().equals(submissionRef);
    }

    @Override
    public Optional<CountedPrompt> find(UUID userId, UUID questionId) {
        return Optional.ofNullable(rows.get(new Key(userId, questionId)));
    }

    @Override
    public boolean release(UUID userId, UUID submissionRef) {
        return rows.entrySet().removeIf(entry -> entry.getKey().userId().equals(userId)
                && entry.getValue().submissionRef().equals(submissionRef));
    }
}
