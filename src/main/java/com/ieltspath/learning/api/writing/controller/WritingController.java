package com.ieltspath.learning.api.writing.controller;

import com.ieltspath.commonsecurity.authorization.LearnerOnly;

import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.api.writing.dto.request.SubmitEssayRequest;
import com.ieltspath.learning.api.writing.dto.request.SubmitLessonEssayToExaminerRequest;
import com.ieltspath.learning.api.writing.dto.response.WritingSubmissionResponse;
import com.ieltspath.learning.application.writing.result.EssayHistoryResult;
import com.ieltspath.learning.application.writing.result.WritingProgressResult;
import com.ieltspath.learning.application.writing.usecase.GetEssayHistoryUseCase;
import com.ieltspath.learning.application.writing.usecase.GetWritingProgressUseCase;
import com.ieltspath.learning.application.writing.usecase.GetWritingSubmissionUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitEssayRevisionUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitLessonEssayToExaminerUseCase;
import com.ieltspath.learning.application.writing.usecase.SubmitLessonEssayUseCase;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Lesson essays, graded by the LLM within the request (contract {@code lesson-writing-v1}). */
@RestController
@RequestMapping("/api/learning")
@RequiredArgsConstructor
@LearnerOnly
public class WritingController {
    private final CurrentUserProvider currentUser;
    private final GetWritingSubmissionUseCase getWritingSubmissionUseCase;
    private final SubmitLessonEssayUseCase submitLessonEssayUseCase;
    private final SubmitLessonEssayToExaminerUseCase submitLessonEssayToExaminerUseCase;
    private final SubmitEssayRevisionUseCase submitEssayRevisionUseCase;
    private final GetEssayHistoryUseCase getEssayHistoryUseCase;
    private final GetWritingProgressUseCase getWritingProgressUseCase;

    @PostMapping("/lessons/{lessonId}/essays/{blockId}/submissions")
    public WritingSubmissionResponse submit(@PathVariable("lessonId") UUID lessonId,
                                            @PathVariable("blockId") UUID blockId,
                                            @Valid @RequestBody SubmitEssayRequest request) {
        return WritingSubmissionResponse.from(submitLessonEssayUseCase.execute(currentUser.requireUserId(), lessonId, blockId,
                request.requestId(), request.essayText()));
    }

    /**
     * Sends the essay of a lesson's writing block to the examiner the learner chose instead of the AI. The response is the
     * submission, status AWAITING_EXAMINER; the block is done once the review has been asked for. The examiner's review is
     * read from {@code /api/learning/writing-submissions/{id}/human-review}.
     */
    @PostMapping("/lessons/{lessonId}/essays/{blockId}/examiner-submissions")
    public WritingSubmissionResponse submitToExaminer(@PathVariable("lessonId") UUID lessonId,
                                                      @PathVariable("blockId") UUID blockId,
                                                      @Valid @RequestBody SubmitLessonEssayToExaminerRequest request) {
        return WritingSubmissionResponse.from(submitLessonEssayToExaminerUseCase.execute(currentUser.requireUserId(),
                lessonId, blockId, request.requestId(), request.essayText(), request.examinerId()));
    }

    @GetMapping("/writing-submissions/{id}")
    public WritingSubmissionResponse get(@PathVariable("id") UUID id) {
        return WritingSubmissionResponse.from(getWritingSubmissionUseCase.execute(currentUser.requireUserId(), id));
    }

    /** Rewrites the graded essay {@code id} and sends it again; see contract {@code essay-revision-v1}. */
    @PostMapping("/writing-submissions/{id}/revisions")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('CUSTOMER')")
    public WritingSubmissionResponse revise(@PathVariable("id") UUID id,
                                            @Valid @RequestBody SubmitEssayRequest request) {
        return WritingSubmissionResponse.from(submitEssayRevisionUseCase.execute(currentUser.requireUserId(), id,
                request.requestId(), request.essayText()));
    }

    @GetMapping("/writing-submissions/{id}/history")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('CUSTOMER')")
    public EssayHistoryResult history(@PathVariable("id") UUID id) {
        return getEssayHistoryUseCase.execute(currentUser.requireUserId(), id);
    }

    /** Progress across the learner's first graded essays; see contract {@code writing-progress-v1}. */
    @GetMapping("/writing/progress")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('CUSTOMER')")
    public WritingProgressResult progress(@RequestParam(value = "task", required = false) String task,
                                          @RequestParam(value = "limit", required = false) Integer limit) {
        return getWritingProgressUseCase.execute(currentUser.requireUserId(), task, limit);
    }
}
