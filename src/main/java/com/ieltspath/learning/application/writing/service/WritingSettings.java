package com.ieltspath.learning.application.writing.service;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** {@code learning.writing.*}. The daily limit counts essays per learner and day. */
@Validated
@ConfigurationProperties("learning.writing")
public record WritingSettings(
        @DefaultValue("3") @Min(1) int pointCost,
        @DefaultValue("50") @Min(1) int minWords,
        @DefaultValue("1000") @Min(1) int maxWords,
        @DefaultValue("10000") @Min(1) int maxChars,
        @DefaultValue("120") @Min(1) int staleGradingSeconds,
        @DefaultValue("20") @Min(1) int dailyGradingLimit,
        @DefaultValue("20") @Min(1) int premiumDailyGradingLimit,
        @DefaultValue("Asia/Ho_Chi_Minh") @NotBlank String quotaTimezone,
        @DefaultValue("2") @Min(1) int progressFixedAfter) {

    /** Settings built without Spring, as unit tests do. */
    public static WritingSettings defaults() {
        return new WritingSettings(3, 50, 1000, 10000, 120, 20, 20, "Asia/Ho_Chi_Minh", 2);
    }

    @AssertTrue(message = "Số từ tối thiểu phải nhỏ hơn số từ tối đa.")
    public boolean isWordRangeValid() {
        return minWords < maxWords;
    }
}
