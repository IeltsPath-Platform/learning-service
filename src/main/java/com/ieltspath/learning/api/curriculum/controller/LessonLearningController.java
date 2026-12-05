package com.ieltspath.learning.api.curriculum.controller;

import com.ieltspath.commonsecurity.authorization.LearnerOnly;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.curriculum.dto.request.SubmitExerciseRequest;
import com.ieltspath.learning.api.curriculum.dto.response.CompletionResponse;
import com.ieltspath.learning.api.curriculum.dto.response.LessonResponse;
import com.ieltspath.learning.api.curriculum.dto.response.SubmissionResponse;
import com.ieltspath.learning.api.curriculum.dto.response.TopicResponse;
import com.ieltspath.learning.api.mastery.dto.response.MasteryResponse;
import com.ieltspath.learning.application.curriculum.result.TopicLessonsResult;
import com.ieltspath.learning.application.curriculum.usecase.CompleteLessonUseCase;
import com.ieltspath.learning.application.curriculum.usecase.GetLessonUseCase;
import com.ieltspath.learning.application.curriculum.usecase.GetTopicLessonsUseCase;
import com.ieltspath.learning.application.curriculum.usecase.RefreshLearningTopicsUseCase;
import com.ieltspath.learning.application.curriculum.usecase.SubmitLessonExerciseUseCase;
import com.ieltspath.learning.application.mastery.usecase.GetMasteryUseCase;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/learning")
@RequiredArgsConstructor
@LearnerOnly
public class LessonLearningController {
    private final CurrentUserProvider currentUser;
    private final RefreshLearningTopicsUseCase refreshLearningTopicsUseCase;
    private final GetTopicLessonsUseCase getTopicLessonsUseCase;
    private final GetLessonUseCase getLessonUseCase;
    private final SubmitLessonExerciseUseCase submitLessonExerciseUseCase;
    private final CompleteLessonUseCase completeLessonUseCase;
    private final GetMasteryUseCase getMasteryUseCase;

    @GetMapping("/topics")
    public List<TopicResponse> topics() {
        return refreshLearningTopicsUseCase.execute(currentUser.requireUserId()).stream()
                .map(TopicResponse::from)
                .toList();
    }

    @GetMapping("/topics/{id}/lessons")
    public TopicLessonsResult topicLessons(@PathVariable("id") UUID id) {
        return getTopicLessonsUseCase.execute(currentUser.requireUserId(), id);
    }

    @GetMapping("/lessons/{id}")
    public LessonResponse lesson(@PathVariable("id") UUID id) {
        return LessonResponse.from(getLessonUseCase.execute(currentUser.requireUserId(), id));
    }

    @PostMapping("/lessons/{id}/exercises/{blockId}/submissions")
    public SubmissionResponse submit(@PathVariable("id") UUID id, @PathVariable("blockId") UUID blockId,
                                     @Valid @RequestBody SubmitExerciseRequest request) {
        return SubmissionResponse.from(submitLessonExerciseUseCase.execute(
                currentUser.requireUserId(), id, blockId, request.toCommand()));
    }

    @PostMapping("/lessons/{id}/complete")
    public CompletionResponse complete(@PathVariable("id") UUID id) {
        return new CompletionResponse(completeLessonUseCase.execute(currentUser.requireUserId(), id), "COMPLETED");
    }

    @GetMapping("/mastery")
    public List<MasteryResponse> mastery() {
        return getMasteryUseCase.execute(currentUser.requireUserId()).stream()
                .map(MasteryResponse::from)
                .toList();
    }
}
