package com.ieltspath.learning.application.review.service;

import com.ieltspath.learning.application.shared.port.LearningContentClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ErrorTypeTextsTest {
    @Test
    void mapsNameAndFixHintAndDegradesToAnEmptyMapWhenContentFailsAndNothingWasKept() {
        LearningContentClient content = mock(LearningContentClient.class);
        when(content.activeErrorTypes()).thenThrow(new IllegalStateException("unavailable"));
        var subject = new ErrorTypeTexts(content);

        assertThat(subject.byCode()).isEqualTo(Map.of());

        org.mockito.Mockito.doReturn(List.of(
                new LearningContentClient.ErrorType("SPELLING", "Spelling", "LANGUAGE", 1, "Check spelling")))
                .when(content).activeErrorTypes();
        var fresh = new ErrorTypeTexts(content);
        assertThat(fresh.byCode()).containsEntry("SPELLING", new ErrorTypeTexts.Text("Spelling", "Check spelling"));
    }

    @Test
    void keepsTheTextsAlreadyReadWhenContentFailsLater() {
        var now = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.parse("2026-12-05T00:00:00Z"));
        java.time.Clock clock = new java.time.Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public java.time.Instant instant() { return now.get(); }
        };
        LearningContentClient content = mock(LearningContentClient.class);
        when(content.activeErrorTypes()).thenReturn(List.of(
                new LearningContentClient.ErrorType("SPELLING", "Spelling", "LANGUAGE", 1, "Check spelling")));
        var subject = new ErrorTypeTexts(content, clock);
        var spelling = new ErrorTypeTexts.Text("Spelling", "Check spelling");
        assertThat(subject.byCode()).containsEntry("SPELLING", spelling);

        now.set(now.get().plusSeconds(6 * 60));
        when(content.activeErrorTypes()).thenThrow(new IllegalStateException("unavailable"));
        assertThat(subject.byCode()).containsEntry("SPELLING", spelling);
        assertThat(subject.known()).containsEntry("SPELLING", spelling);
    }
}
