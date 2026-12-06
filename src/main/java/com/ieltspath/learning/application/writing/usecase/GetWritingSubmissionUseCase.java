package com.ieltspath.learning.application.writing.usecase;

import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.writing.result.WritingSubmissionResult;
import com.ieltspath.learning.application.writing.service.WritingSubmissionViewAssembler;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Only the owner reads a submission; another learner's id is not found. Reading a graded essay whose points are still
 * owed settles it: the grading job cannot debit a learner's wallet, so the learner's own read does, once. A debit that
 * failed before (not enough points, Access down) is tried again on the next read; the web stops asking on its own once a
 * debit has failed and reads again only when the learner asks to retry.
 */
@Service
public class GetWritingSubmissionUseCase {
    private final WritingSubmissionRepository essays;
    private final WritingSubmissionViewAssembler view;
    private SettleWritingSubmissionUseCase settlement;

    public GetWritingSubmissionUseCase(WritingSubmissionRepository essays, WritingSubmissionViewAssembler view) {
        this.essays = essays;
        this.view = view;
    }

    @Autowired(required = false)
    void setSettlement(SettleWritingSubmissionUseCase settlement) {
        this.settlement = settlement;
    }

    public WritingSubmissionResult execute(UUID userId, UUID submissionId) {
        WritingSubmission submission = essays.findOwned(submissionId, userId)
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy bài nộp."));
        if (settlement != null && submission.status() == WritingSubmissionStatus.PAYMENT_PENDING) {
            try {
                return settlement.settle(submission);
            } catch (LearningRequestException paymentFailed) {
                // The debit failure is stored on the submission, which the learner reads below.
                return essays.findOwned(submissionId, userId).map(view::assemble).orElseThrow();
            }
        }
        return view.assemble(submission);
    }
}
