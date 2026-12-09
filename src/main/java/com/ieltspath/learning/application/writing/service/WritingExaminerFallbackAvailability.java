package com.ieltspath.learning.application.writing.service;

import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.practice.vo.PracticeOrigin;
import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import com.ieltspath.learning.domain.writing.repository.HumanReviewRequestRepository;
import org.springframework.stereotype.Service;

@Service
public class WritingExaminerFallbackAvailability {
    private final PracticeAttemptRepository attempts;
    private final ExaminerFallbackRepository sends;
    private final HumanReviewRequestRepository requests;
    public WritingExaminerFallbackAvailability(PracticeAttemptRepository attempts, ExaminerFallbackRepository sends,
                                               HumanReviewRequestRepository requests) {
        this.attempts = attempts; this.sends = sends; this.requests = requests;
    }
    public boolean reviewEssay(WritingSubmission essay) {
        return essay.practiceAttemptId() != null && attempts.findOwned(essay.userId(), essay.practiceAttemptId())
                .map(attempt -> attempt.origin() == PracticeOrigin.FREE).orElse(false);
    }
    public boolean available(WritingSubmission essay) {
        if (essay.canRequestExaminerFallback()) return !reviewEssay(essay);
        return essay.status() == WritingSubmissionStatus.AWAITING_EXAMINER && sends.find(essay.id()).isPresent()
                && requests.findReviewId(essay.id()).isEmpty();
    }
}
