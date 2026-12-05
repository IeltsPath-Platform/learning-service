package com.ieltspath.learning.api.assessment.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.assessment.dto.response.TestGradesResponse;
import com.ieltspath.learning.application.assessment.usecase.GetTestGradesUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The detail behind the Writing and Speaking bands of the learner's placement report. */
@RestController
@RequestMapping("/api/learning/test-grades")
@PreAuthorize("hasRole('CUSTOMER')")
@RequiredArgsConstructor
public class TestGradeController {
    private final CurrentUserProvider currentUser;
    private final GetTestGradesUseCase grades;

    @GetMapping("/{attemptId}")
    public TestGradesResponse get(@PathVariable UUID attemptId) {
        return TestGradesResponse.from(grades.execute(currentUser.requireUserId(), attemptId));
    }
}
