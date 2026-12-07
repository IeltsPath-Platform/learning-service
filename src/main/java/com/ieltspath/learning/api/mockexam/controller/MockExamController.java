package com.ieltspath.learning.api.mockexam.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.mockexam.dto.request.StartMockExamRequest;
import com.ieltspath.learning.api.mockexam.dto.response.StartMockExamResponse;
import com.ieltspath.learning.api.mockexam.dto.response.MockExamCatalogResponse;
import com.ieltspath.learning.application.mockexam.usecase.ListMockExamsUseCase;
import com.ieltspath.learning.application.mockexam.usecase.StartMockExamUseCase;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/learning/mock-exams")
@RequiredArgsConstructor
public class MockExamController {
    private final CurrentUserProvider currentUser;
    private final StartMockExamUseCase startMockExam;
    private final ListMockExamsUseCase listMockExams;

    /** Published mock exams with the fee this learner would pay and whether each needs Premium. */
    @GetMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public MockExamCatalogResponse catalog() {
        return MockExamCatalogResponse.from(listMockExams.execute());
    }

    /** Repeating the request with the same Idempotency-Key never charges twice and returns the same exam. */
    @PostMapping("/starts")
    @PreAuthorize("hasRole('CUSTOMER')")
    public StartMockExamResponse start(@Valid @RequestBody StartMockExamRequest request,
                                       @RequestHeader("Idempotency-Key") UUID requestId) {
        return StartMockExamResponse.from(startMockExam.execute(currentUser.requireUserId(),
                request.packageVersionId(), requestId));
    }
}