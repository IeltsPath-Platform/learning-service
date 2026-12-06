package com.ieltspath.learning.application.staff.service;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Limits on reporting AI results. A learner sends at most {@code dailyLimit} reports in a rolling 24 hours, whatever
 * became of them, and only a result graded within the last {@code maxAgeDays} days can be reported. An examiner should
 * answer a report within {@code responseHours} of it being sent; the deadline is kept with the report.
 */
@Validated
@ConfigurationProperties("learning.ai-result-report")
public record AiResultReportSettings(@DefaultValue("5") @Min(1) int dailyLimit,
                                     @DefaultValue("30") @Min(1) int maxAgeDays,
                                     @DefaultValue("72") @Min(1) int responseHours) {
    public static AiResultReportSettings defaults() { return new AiResultReportSettings(5, 30, 72); }

    public java.time.Duration responseTime() { return java.time.Duration.ofHours(responseHours); }
}
