package com.ieltspath.learning.application.assessment.result;

import java.util.List;
import java.util.Map;

/**
 * The detailed grading of an Assessment test, as far as Learning graded it. {@code speaking} is null when no recording was
 * sent; its {@code result} has the shape of a Speaking practice result and is null unless graded, and its
 * {@code failureCode} says why a {@code FAILED} one has no grade. {@code writing} holds the essays that were graded.
 */
public record TestGradesResult(Speaking speaking, List<TestEssayGrade> writing) {
    public record Speaking(String status, Map<String, Object> result, String failureCode) { }
}
