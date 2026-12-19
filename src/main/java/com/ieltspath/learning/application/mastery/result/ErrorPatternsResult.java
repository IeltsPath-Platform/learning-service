package com.ieltspath.learning.application.mastery.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The learner's recurring Reading and Listening error codes, ones still open first. */
public record ErrorPatternsResult(List<Item> items) {
    public ErrorPatternsResult {
        items = List.copyOf(items);
    }

    /**
     * {@code tier} and {@code mastery} are those of the code's own trap knowledge point, null while it has no profile;
     * {@code fixed} is true once that tier is MAINTAIN.
     */
    public record Item(String errorCode, String errorName, String fixHint, List<String> skills,
                       UUID trapKnowledgePointId, UUID parentKnowledgePointId, int timesMade, Instant lastMadeAt,
                       String tier, Double mastery, boolean fixed) {}
}
