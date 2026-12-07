package com.ieltspath.learning.domain.writing.vo;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The prompt is frozen with the submission as JSON, so a prompt stored before short writing must still read. */
class EssayPromptJsonTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void aShortPromptKeepsItsRangeFormatAndChecklistThroughStorage() throws Exception {
        var prompt = new EssayPrompt(UUID.randomUUID(), "Describe the chart.", "SHORT", 20, null, "Tea 40.", "Sample",
                List.of(), List.of(UUID.randomUUID()), UUID.randomUUID(), "PARAGRAPH", 80,
                List.of(new EssayPrompt.ChecklistItem("OV", UUID.randomUUID(), "States the trend"),
                        new EssayPrompt.ChecklistItem("NO_POINT", null, "Does something")));

        var stored = json.writeValueAsString(prompt);
        var restored = json.readValue(stored, EssayPrompt.class);

        assertEquals(prompt, restored);
        assertTrue(restored.shortPrompt());
        assertFalse(json.readTree(stored).has("short"), "the helper is not a stored property");
        assertFalse(json.readTree(stored).has("shortPrompt"));
    }

    @Test
    void aPromptStoredBeforeShortWritingReadsWithNoChecklistAndNoRange() throws Exception {
        var restored = json.readValue("{\"questionVersionId\":\"" + UUID.randomUUID() + "\",\"stem\":\"Q\","
                + "\"task\":\"TASK_2\",\"minWords\":250,\"passBand\":6.0,\"images\":[],\"knowledgePointIds\":[]}",
                EssayPrompt.class);

        assertEquals(new BigDecimal("6.0"), restored.passBand());
        assertEquals(List.of(), restored.checklist());
        assertNull(restored.format());
        assertNull(restored.maxWords());
        assertFalse(restored.shortPrompt());
    }

    @Test
    void theChecklistOfAnAnswerSpecKeepsValidItemsOnlyAndReadsTheirPointIds() {
        UUID point = UUID.randomUUID();
        var items = EssayPrompt.checklistOf(List.of(
                Map.of("code", "A", "criterion", "Does A", "knowledgePointId", point.toString()),
                Map.of("code", "B", "criterion", "Does B", "knowledgePointId", "not-a-uuid"),
                Map.of("code", "C", "criterion", "Does C"),
                Map.of("code", "A", "criterion", "Repeated code"),
                Map.of("code", " ", "criterion", "Blank code"),
                Map.of("code", "D", "criterion", " "),
                "not an object"));

        assertEquals(List.of("A", "B", "C"), items.stream().map(EssayPrompt.ChecklistItem::code).toList());
        assertEquals(point, items.get(0).knowledgePointId());
        assertNull(items.get(1).knowledgePointId());
        assertNull(items.get(2).knowledgePointId());
        assertEquals(List.of(), EssayPrompt.checklistOf(null));
        assertEquals(List.of(), EssayPrompt.checklistOf("x"));
    }
}
