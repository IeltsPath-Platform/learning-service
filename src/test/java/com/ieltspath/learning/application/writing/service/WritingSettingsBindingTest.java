package com.ieltspath.learning.application.writing.service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Writing settings bind from the configuration keys, and a key that is not set keeps its default. */
class WritingSettingsBindingTest {
    @Test
    void theLimitsBindFromTheirKeysAndTheRestKeepTheirDefaults() {
        WritingSettings settings = new Binder(new MapConfigurationPropertySource(Map.of(
                "learning.writing.point-cost", "4",
                "learning.writing.premium-daily-grading-limit", "40")))
                .bind("learning.writing", WritingSettings.class).get();

        assertEquals(4, settings.pointCost());
        assertEquals(40, settings.premiumDailyGradingLimit());
        assertEquals(20, settings.dailyGradingLimit());
        assertEquals(50, settings.minWords());
        assertEquals(1000, settings.maxWords());
    }
}
