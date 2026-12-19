package com.ieltspath.learning.application.review.service;

import com.ieltspath.learning.application.shared.port.GradingContent;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Best-effort lookup of learner-facing text for error types. The texts are display only and change rarely, so they are
 * kept in memory for a few minutes: a request reads them just before its transaction opens ({@link #byCode}) and uses
 * {@link #known} inside it, which never calls Content.
 */
@Service
public class ErrorTypeTexts {
    private static final Logger log = LoggerFactory.getLogger(ErrorTypeTexts.class);
    private static final Duration FRESH_FOR = Duration.ofMinutes(5);
    private static final Duration RETRY_AFTER_FAILURE = Duration.ofSeconds(30);

    private final GradingContent content;
    private final Clock clock;
    private volatile Entry entry;

    @Autowired
    public ErrorTypeTexts(GradingContent content) {
        this(content, Clock.systemUTC());
    }

    ErrorTypeTexts(GradingContent content, Clock clock) {
        this.content = content;
        this.clock = clock;
    }

    /** The texts, from Content when the kept ones are older than a few minutes; empty (or the older ones) if Content fails. */
    public Map<String, Text> byCode() {
        Entry current = entry;
        Instant now = clock.instant();
        if (current != null && now.isBefore(current.until())) return current.texts();
        try {
            Map<String, Text> texts = load();
            entry = new Entry(texts, now.plus(FRESH_FOR));
            return texts;
        } catch (RuntimeException exception) {
            log.warn("Unable to load active error type text: {}", exception.getMessage());
            Map<String, Text> kept = current == null ? Map.of() : current.texts();
            entry = new Entry(kept, now.plus(RETRY_AFTER_FAILURE));
            return kept;
        }
    }

    /** What has been read so far, with no call to Content; safe inside a transaction. */
    public Map<String, Text> known() {
        Entry current = entry;
        return current == null ? Map.of() : current.texts();
    }

    private Map<String, Text> load() {
        var errorTypes = content.activeErrorTypes();
        if (errorTypes == null) return Map.of();
        return errorTypes.stream().filter(type -> type != null && type.code() != null)
                .collect(Collectors.toMap(LearningContentClient.ErrorType::code,
                        type -> new Text(type.name(), type.fixHint(), type.skills()), (first, ignored) -> first));
    }

    private record Entry(Map<String, Text> texts, Instant until) {}

    /** {@code skills} are the skills the code applies to, empty when Content does not say. */
    public record Text(String name, String fixHint, List<String> skills) {
        public Text {
            skills = skills == null ? List.of() : List.copyOf(skills);
        }

        public Text(String name, String fixHint) {
            this(name, fixHint, List.of());
        }
    }
}
