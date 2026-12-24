package com.ieltspath.learning.infrastructure.persistence;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The payload column of {@code essay_grading_jobs}, as the rows of the tests Learning once graded itself hold it. Nothing
 * writes such rows any more, but learners still read them.
 */
public final class StoredEssayRequests {
    private StoredEssayRequests() {
    }

    public static Map<String, Object> payload(UUID attempt, UUID user, UUID attemptItem, UUID questionVersion, String stem,
                                              BigDecimal passBand, List<UUID> knowledgePoints, String essay) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("attempt_item_id", attemptItem);
        item.put("question_version_id", questionVersion);
        item.put("stem", stem);
        item.put("task", "TASK_2");
        item.put("min_words", 250);
        item.put("pass_band", passBand);
        item.put("chart_facts", null);
        item.put("knowledge_point_ids", knowledgePoints);
        item.put("essay_text", essay);
        return Map.of("event_type", "EssayGradingRequested.v1", "source", "assessment-service",
                "data", Map.of("attempt_id", attempt, "user_id", user, "items", Arrays.asList(item)));
    }
}
