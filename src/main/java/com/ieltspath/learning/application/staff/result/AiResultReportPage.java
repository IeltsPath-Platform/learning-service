package com.ieltspath.learning.application.staff.result;

import java.util.List;
import java.util.UUID;

/**
 * One page of a learner's reports, newest first. {@code hasNext} says whether another page follows; each item is the
 * report view with the start of the question or test title of the result it is about ({@code promptPreview}, at most 160
 * characters, null when the result is gone or kept none) and, for a test essay, the Assessment {@code attemptId} its
 * result opens at (null for any other report).
 */
public record AiResultReportPage(List<Item> items, int page, int size, boolean hasNext) {
    public record Item(AiResultReportView report, String promptPreview, UUID attemptId) {}
}
