package com.ieltspath.learning.application.practice.result;

import java.math.BigDecimal;
import java.util.UUID;

public record PracticeTestMilestoneResult(UUID packageId, UUID packageVersionId, String code, String title,
                                          int afterTopicSequence, String status, BigDecimal percent, boolean awaitingExaminer) {
    public PracticeTestMilestoneResult(UUID packageId, UUID packageVersionId, String code, String title,
                                      int afterTopicSequence, String status, BigDecimal percent) {
        this(packageId, packageVersionId, code, title, afterTopicSequence, status, percent, false);
    }
}
