package com.ieltspath.learning.domain.speaking.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Which Speaking submissions the learner sent to an examiner, and the id of that review in Assessment. */
public interface SpeakingHumanReviewRequestRepository {
    Optional<UUID> findReviewId(UUID submissionId);

    /** The submission of the learner's review request, found by the review id Assessment holds; empty for anyone else's. */
    Optional<UUID> findSubmissionId(UUID reviewSubmissionId, UUID userId);

    /** Remembers the request; false when the submission already has one (the first request is kept). */
    boolean insert(UUID submissionId, UUID userId, UUID reviewSubmissionId);
    void delete(UUID submissionId, UUID reviewSubmissionId);

    /** The learner's requests, newest first, one page: {@code offset} rows are skipped and at most {@code limit} returned. */
    List<Requested> findByUser(UUID userId, int limit, int offset);

    /** A submission sent to an examiner, with enough of it to recognise it in a list. {@code title} may be null. */
    record Requested(UUID submissionId, UUID reviewSubmissionId, String scope, String title, int recordingCount,
                     Instant requestedAt) {}
}
