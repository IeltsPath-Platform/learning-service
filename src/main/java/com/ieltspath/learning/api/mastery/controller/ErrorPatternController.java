package com.ieltspath.learning.api.mastery.controller;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.application.mastery.result.ErrorPatternsResult;
import com.ieltspath.learning.application.mastery.usecase.GetErrorPatternsUseCase;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The learner's recurring Reading and Listening error codes; read only. */
@RestController
@RequestMapping("/api/learning/error-patterns")
@PreAuthorize("hasRole('CUSTOMER')")
public class ErrorPatternController {
    private final CurrentUserProvider currentUser;
    private final GetErrorPatternsUseCase errorPatterns;

    public ErrorPatternController(CurrentUserProvider currentUser, GetErrorPatternsUseCase errorPatterns) {
        this.currentUser = currentUser;
        this.errorPatterns = errorPatterns;
    }

    @GetMapping
    public ErrorPatternsResult mine() {
        return errorPatterns.execute(currentUser.requireUserId());
    }
}
