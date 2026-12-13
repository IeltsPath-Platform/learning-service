package com.ieltspath.learning.application.shared.port;

import java.util.List;
import java.util.Optional;

/** Topics for display only; never decide access, price or a stored learning value from this catalog. */
public interface TopicCatalog {
    List<LearningContentClient.Topic> topics(boolean includeErrorTraps);

    /** The topics already held, without ever asking Content; the only read allowed while a transaction is open. */
    default Optional<List<LearningContentClient.Topic>> cached(boolean includeErrorTraps) {
        return Optional.empty();
    }

    /** Reads Content on every call. */
    static TopicCatalog direct(CurriculumContent content) {
        return includeErrorTraps -> includeErrorTraps ? content.getTopicSequence(true) : content.getTopicSequence();
    }
}
