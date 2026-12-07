package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.PracticeContent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Free writing is graded against the band rubric, so a short writing prompt is never offered for it. */
class FreeWritingPromptsTest {
    private final PracticeContent content = mock(PracticeContent.class);
    private final FreeWritingPrompts prompts = new FreeWritingPrompts(content);
    private final UUID version = UUID.randomUUID();
    private final UUID task2 = UUID.randomUUID();
    private final UUID shortPrompt = UUID.randomUUID();

    private LearningContentClient.Item essay(UUID id, Map<String, Object> spec) {
        return new LearningContentClient.Item(id, 1, "Prompt", null, spec, null, BigDecimal.ONE, List.of());
    }

    private void practiceTestWith(LearningContentClient.Item... items) {
        when(content.getPackageVersion(version)).thenReturn(new LearningContentClient.PackageVersion(version,
                UUID.randomUUID(), "PRACTICE_TEST", null, Map.of(), List.of(new LearningContentClient.Section(
                UUID.randomUUID(), "Writing", "WRITING", null, 1, null, List.of(items)))));
    }

    @Test
    void anOrdinaryEssayOfAPracticeTestIsOffered() {
        practiceTestWith(essay(task2, Map.of("type", "ESSAY", "task", "TASK_2", "passBand", 6.0)));

        assertEquals(task2, prompts.find(version, task2).questionVersionId());
    }

    @Test
    void aShortWritingPromptIsNotFoundForFreeWriting() {
        practiceTestWith(essay(shortPrompt, Map.of("type", "ESSAY", "task", "SHORT")),
                essay(task2, Map.of("type", "ESSAY", "task", "TASK_2", "passBand", 6.0)));

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> prompts.resolve(version, shortPrompt));

        assertEquals(404, refused.getStatus());
        assertEquals("NOT_FOUND", refused.getCode());
        assertEquals(task2, prompts.resolve(version, task2).item().questionVersionId());
    }
}
