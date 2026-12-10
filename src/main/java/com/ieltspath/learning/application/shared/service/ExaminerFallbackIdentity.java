package com.ieltspath.learning.application.shared.service;

import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository;
import com.ieltspath.learning.domain.shared.repository.ExaminerFallbackRepository.Send;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Stable identities shared by dispatch, completion and closure of one send. */
public final class ExaminerFallbackIdentity {
    private ExaminerFallbackIdentity() { }

    public static UUID requestId(UUID submissionId, int generation) {
        return UUID.nameUUIDFromBytes(("human-review:" + submissionId + (generation == 1 ? "" : ":" + generation))
                .getBytes(StandardCharsets.UTF_8));
    }

    public static boolean matches(Send send, UUID reviewId, ExaminerFallbackRepository sends) {
        if (reviewId == null) return false;
        if (send.reviewSubmissionId() != null) return send.reviewSubmissionId().equals(reviewId);
        if (requestId(send.submissionId(), send.generation()).equals(reviewId)) return true;
        // An older Assessment can complete its random review id before the create response is stored.
        // Only the first accepted send is unambiguous; refused predecessors cannot emit a completion.
        return !sends.hasEarlierAcceptedSend(send.submissionId(), send.generation());
    }
}
