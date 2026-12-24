package com.ieltspath.learning.domain.writing.repository;

import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.vo.WritingProgressEssay;
import com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface WritingSubmissionRepository {
    Optional<WritingSubmission> findByRequestId(UUID requestId);

    /** Row lock on the submission; requires a transaction. */
    Optional<WritingSubmission> findForUpdate(UUID id);

    Optional<WritingSubmission> findOwned(UUID id, UUID userId);

    /** The learner's GRADING submissions for the block. */
    List<WritingSubmission> findGrading(UUID userId, UUID blockId);

    /** The learner's essay on this lesson block that is graded and still waits for its points to be debited. */
    Optional<WritingSubmission> findPaymentPending(UUID userId, UUID blockId);

    /** The same as {@link #findPaymentPending}, for one essay question of a practice attempt. */
    Optional<WritingSubmission> findPaymentPendingForPractice(UUID userId, UUID practiceAttemptId, UUID questionVersionId);

    /** The same as {@link #findPaymentPending}, for one free-writing essay question. */
    Optional<WritingSubmission> findPaymentPendingFree(UUID userId, UUID questionVersionId);

    /** The learner's GRADING submissions for one essay question of a practice attempt. */
    List<WritingSubmission> findGradingForPractice(UUID userId, UUID practiceAttemptId, UUID questionVersionId);

    /** The learner's GRADING free-writing submissions for one essay question. */
    List<WritingSubmission> findGradingFree(UUID userId, UUID questionVersionId);

    /**
     * The learner's newest free-writing essay for the question that was sent to an examiner (a review was asked for);
     * whether the examiner has finished it is known to Assessment, not here.
     */
    Optional<WritingSubmission> findLatestSentToExaminer(UUID userId, UUID questionVersionId);

    /** The newest submission of each essay question of the attempt, keyed by question version. */
    Map<UUID, WritingSubmission> latestForPractice(UUID userId, UUID practiceAttemptId);

    /**
     * The first essay of the question in the attempt that was GRADED (by the time it was graded); empty while none is.
     * It is the essay that decides a review: a later one is a revision for practice only.
     */
    Optional<WritingSubmission> firstGradedForPractice(UUID userId, UUID practiceAttemptId, UUID questionVersionId);

    /**
     * The graded essay that failed the learner's most recent answered prompt of the review: the first graded essay of the
     * newest review set that was not passed. Empty when the review has no failed prompt.
     */
    Optional<WritingSubmission> latestFailedForReview(UUID userId, UUID reviewId);

    /**
     * Inserts a new submission, or writes a loaded one only if it is still in {@link WritingSubmission#persistedStatus()};
     * false when another request changed it first. Moves out of GRADING happen without the learner's lock, so this
     * check is what keeps two requests from overwriting each other.
     */
    boolean save(WritingSubmission submission);

    /**
     * Claims up to {@code limit} GRADING submissions for the grading job, oldest first: ones never claimed and ones
     * whose claim is older than {@code leaseBefore}, while they have been claimed fewer than {@code maxAttempts} times.
     * Rows other workers hold are skipped, and so are essays sent to grading-service.
     */
    List<WritingSubmission> claimGrading(int limit, java.time.Instant now, java.time.Instant leaseBefore, int maxAttempts);

    /**
     * Locks the oldest GRADING submission not yet sent to grading-service, leaving out one Learning claimed for its own
     * grading after {@code leaseBefore}; requires a transaction. Rows other workers hold are skipped.
     */
    Optional<WritingSubmission> lockUnsentGrading(java.time.Instant leaseBefore);

    /** GRADING submissions claimed {@code maxAttempts} times whose last claim expired become FAILED; returns how many. */
    int failUnfinishedGrading(java.time.Instant leaseBefore, int maxAttempts, String failureCode);

    /** Whether a revision of the submission exists that is not FAILED (graded, or being graded). */
    boolean hasActiveRevision(UUID submissionId);

    /** The graded revision of the submission, if any. */
    Optional<WritingSubmission> findGradedRevision(UUID submissionId);

    /**
     * The learner's newest GRADED first submissions of one task, newest first, at most {@code limit}. Revisions are
     * left out: a revised essay shows the feedback, not the level the learner wrote at unaided.
     */
    List<WritingProgressEssay> findFirstGradedEssays(UUID userId, String task, int limit);

    /** Whether the learner has a GRADED, passed submission for the block, other than {@code excludeId}. */
    boolean blockPassed(UUID userId, UUID blockId, UUID excludeId);

    /**
     * The blocks, among {@code blockIds}, whose writing the learner has finished: a lesson essay that is GRADED (passed or
     * not), or one sent to an examiner whose review request is stored and not closed. Grading, payment pending, failed
     * essays and an essay waiting for an examiner without a request do not finish a block.
     */
    Set<UUID> doneBlocks(UUID userId, Collection<UUID> blockIds);

    /** Newest submission and whether the block was ever passed, per essay block; one query. */
    Map<UUID, BlockSummary> summarizeBlocks(UUID userId, Collection<UUID> blockIds);

    /** The grade of the newest submission is set only when it is GRADED, so a withheld grade never leaks. */
    record BlockSummary(UUID latestId, WritingSubmissionStatus latestStatus, BigDecimal latestOverallBand,
                        Boolean latestPassed, boolean passed, String failureCode, boolean fallbackPending) {
        public BlockSummary(UUID latestId, WritingSubmissionStatus latestStatus, BigDecimal latestOverallBand,
                            Boolean latestPassed, boolean passed) {
            this(latestId, latestStatus, latestOverallBand, latestPassed, passed, null, false);
        }
        public boolean examinerFallbackAvailable() {
            return com.ieltspath.learning.domain.writing.aggregate.WritingSubmission.canRequestExaminerFallback(latestStatus, failureCode)
                    || (latestStatus == WritingSubmissionStatus.AWAITING_EXAMINER && fallbackPending);
        }
    }
}
