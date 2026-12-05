package com.ieltspath.learning.domain.staff.repository;

import com.ieltspath.learning.domain.staff.aggregate.AiResultReport;
import com.ieltspath.learning.domain.staff.vo.AiResultSubjectType;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Reports of AI grading results; there is at most one per graded result. */
public interface AiResultReportRepository {
    /** Stores a new report; false when the subject already has one, which stays as it is. */
    boolean insert(AiResultReport report);

    Optional<AiResultReport> findById(UUID id);

    /** Row lock on the report; requires a transaction. */
    Optional<AiResultReport> findForUpdate(UUID id);

    Optional<AiResultReport> findBySubject(AiResultSubjectType subjectType, UUID subjectId);

    /**
     * A report with the start of the question or test title of the result it is about, for a list; null when the result no
     * longer exists or never kept one. {@code attemptId} is the Assessment attempt of an {@code ASSESSMENT_ESSAY} report and
     * null for any other.
     */
    record Listing(AiResultReport report, String promptPreview, UUID attemptId) {
        public Listing(AiResultReport report, String promptPreview) {
            this(report, promptPreview, null);
        }
    }

    /** The learner's reports, newest first: up to {@code limit} after skipping {@code offset}, in one query. */
    List<Listing> findByUser(UUID userId, int limit, int offset);

    /** How many reports the learner sent at or after {@code since}, whatever their status. */
    long countSentSince(UUID userId, Instant since);

    /**
     * Which of the learner's gradings (writing or speaking submission ids) an examiner found wrong in their score: an
     * ACCEPTED report with fault SCORE. Such a grading is no evidence and raises no review, even when its Practice set is
     * submitted after the report was decided.
     */
    java.util.Set<UUID> acceptedForScore(UUID userId, java.util.Collection<UUID> subjectIds);

    /** Writes the examiner's decision of a PENDING report; false when it was no longer PENDING. */
    boolean saveResolution(AiResultReport report);
}
