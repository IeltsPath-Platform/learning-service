package com.ieltspath.learning.api.writing.controller;

import com.ieltspath.commonsecurity.authorization.LearnerOnly;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.learning.application.shared.result.ExaminerFallbackResult;
import com.ieltspath.learning.application.writing.usecase.WritingExaminerFallbackUseCase;
import com.ieltspath.learning.application.speaking.usecase.SpeakingExaminerFallbackUseCase;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/learning")
@LearnerOnly
public class ExaminerFallbackController {
    private final CurrentUserProvider user;
    private final WritingExaminerFallbackUseCase writing;
    private final SpeakingExaminerFallbackUseCase speaking;
    public ExaminerFallbackController(CurrentUserProvider user, WritingExaminerFallbackUseCase writing, SpeakingExaminerFallbackUseCase speaking) {
        this.user = user; this.writing = writing; this.speaking = speaking;
    }
    @PostMapping("/writing-submissions/{id}/examiner-fallback")
    public ExaminerFallbackResult writing(@PathVariable UUID id) { return writing.execute(user.requireUserId(), id); }
    public record Consent(Boolean consent) {}
    @PostMapping("/speaking-practice/submissions/{id}/examiner-fallback")
    public ExaminerFallbackResult speaking(@PathVariable UUID id, @RequestBody Consent body) {
        return speaking.execute(user.requireUserId(), id, Boolean.TRUE.equals(body.consent()));
    }
}
