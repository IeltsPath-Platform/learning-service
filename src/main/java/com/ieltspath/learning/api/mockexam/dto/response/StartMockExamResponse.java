package com.ieltspath.learning.api.mockexam.dto.response;

import com.ieltspath.learning.application.mockexam.result.MockExamStartResult;

import java.util.UUID;

/** The exam is read and worked through Assessment with {@code attemptId}; {@code alreadyOpen} means it was open before. */
public record StartMockExamResponse(UUID attemptId, boolean alreadyOpen, int pointsCharged) {
    public static StartMockExamResponse from(MockExamStartResult result) {
        return new StartMockExamResponse(result.attemptId(), result.alreadyOpen(), result.pointsCharged());
    }
}