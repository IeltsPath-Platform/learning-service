package com.ieltspath.learning.application.shared.service;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * How practice essays and Speaking submissions reach grading-service.
 *
 * @param writingEnabled      true sends new essays there; false grades them here. An essay already sent keeps waiting for
 *                            its answer either way, so the switch can be turned at any time.
 * @param speakingEnabled     the same for Speaking submissions
 * @param resendAfter         work without an answer for this long is asked for again, under the same request id
 * @param giveUpAfter         an essay without an answer for this long fails, and the learner can send it again. It must
 *                            stay above the time grading-service needs for all its attempts.
 * @param speakingGiveUpAfter the same for a Speaking submission, which takes longer: every recording is analysed first
 */
@ConfigurationProperties("learning.grading-service")
public record GradingServiceSettings(@DefaultValue("false") boolean writingEnabled,
                                     @DefaultValue("false") boolean speakingEnabled,
                                     @DefaultValue("50") int batchSize,
                                     @DefaultValue("PT5M") Duration resendAfter,
                                     @DefaultValue("PT15M") Duration giveUpAfter,
                                     @DefaultValue("PT30M") Duration speakingGiveUpAfter) {
    public GradingServiceSettings {
        if (batchSize < 1) throw new IllegalArgumentException("learning.grading-service.batch-size must be positive");
        if (resendAfter.isNegative() || resendAfter.isZero() || giveUpAfter.compareTo(resendAfter) <= 0
                || speakingGiveUpAfter.compareTo(resendAfter) <= 0) {
            throw new IllegalArgumentException(
                    "learning.grading-service.give-up-after and speaking-give-up-after must be above resend-after");
        }
    }
}
