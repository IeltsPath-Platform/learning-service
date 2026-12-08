package com.ieltspath.learning.api.mockexam.dto.response;

import com.ieltspath.learning.application.mockexam.usecase.ListMockExamsUseCase;

import java.util.List;
import java.util.UUID;

/** {@code pointCost} is the fee for this learner (0 for Premium); {@code premium} says whether they may open Premium-only exams. */
public record MockExamCatalogResponse(boolean premium, int pointCost, List<Exam> exams) {
    public record Exam(UUID packageId, UUID packageVersionId, String code, String title, boolean premiumOnly,
                       String examQuarter) {}

    public static MockExamCatalogResponse from(ListMockExamsUseCase.Catalog catalog) {
        return new MockExamCatalogResponse(catalog.premium(), catalog.pointCost(), catalog.exams().stream()
                .map(exam -> new Exam(exam.packageId(), exam.packageVersionId(), exam.code(), exam.title(),
                        exam.premiumOnly(), exam.examQuarter())).toList());
    }
}
