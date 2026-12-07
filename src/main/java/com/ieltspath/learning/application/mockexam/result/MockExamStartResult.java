package com.ieltspath.learning.application.mockexam.result;

import java.util.UUID;

/**
 * {@code alreadyOpen}: the learner already had an exam running, so this is that exam and nothing was charged.
 * {@code pointsCharged}: what this start cost, 0 for Premium.
 */
public record MockExamStartResult(UUID attemptId, boolean alreadyOpen, int pointsCharged) {}