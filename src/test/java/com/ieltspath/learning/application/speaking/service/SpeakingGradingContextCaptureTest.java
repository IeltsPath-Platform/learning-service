package com.ieltspath.learning.application.speaking.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.ErrorType;
import com.ieltspath.learning.application.shared.port.TopicCatalog;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpeakingGradingContextCaptureTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void theGraderIsOfferedSpeakingCodesButNeverOnesOnlyAnExaminerCanPick() {
        LearningContentClient content = mock(LearningContentClient.class);
        UUID kp = UUID.randomUUID();
        when(content.activeErrorTypes()).thenReturn(List.of(
                new ErrorType("SPK_TENSE_ERROR", "Sai thì", "GRAMMAR", 2, "hint", kp, null, List.of(), true),
                new ErrorType("SPK_WORD_STRESS", "Nhấn sai trọng âm", "PRONUNCIATION", 2, "hint", kp, null, List.of(), false),
                new ErrorType("SPK_REPEATED_IDEA", "Lặp ý", "COHERENCE", 1, "hint", kp),
                new ErrorType("WRITING_TENSE", "Sai thì (Writing)", "GRAMMAR", 2, "hint", kp, null, List.of(), true)));
        TopicCatalog catalog = mock(TopicCatalog.class);
        SpeakingHistorySummarizer history = mock(SpeakingHistorySummarizer.class);
        when(catalog.topics(false)).thenReturn(List.of());
        when(history.relevantPoints(any())).thenReturn(List.of());
        SpeakingGradingContextCapture capture = new SpeakingGradingContextCapture(content, catalog, history, json);

        SpeakingGradingContext offered = capture.read(capture.capture());

        assertEquals(List.of("SPK_TENSE_ERROR", "SPK_REPEATED_IDEA"),
                offered.errorTypes().stream().map(SpeakingGradingContext.ErrorOption::code).toList());
    }
}
