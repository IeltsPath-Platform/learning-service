package com.ieltspath.learning.api.curriculum.controller;

import com.ieltspath.commonsecurity.authorization.LearnerOnly;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.curriculum.dto.response.LessonResourcesResponse;
import com.ieltspath.learning.application.curriculum.usecase.GetLessonResourcesUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@LearnerOnly
public class LessonResourceController {
    private final CurrentUserProvider currentUser;
    private final GetLessonResourcesUseCase getLessonResources;

    @GetMapping("/api/learning/lessons/{id}/resources")
    public LessonResourcesResponse resources(@PathVariable("id") UUID id) {
        return LessonResourcesResponse.from(getLessonResources.execute(currentUser.requireUserId(), id));
    }
}
