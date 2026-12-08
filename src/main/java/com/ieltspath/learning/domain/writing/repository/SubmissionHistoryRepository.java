package com.ieltspath.learning.domain.writing.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The learner's own past submissions, newest first, one page at a time. A page skips {@code offset} rows and returns at most
 * {@code limit}; the caller asks for one row more than it shows to learn whether another page exists.
 */
public interface SubmissionHistoryRepository {
    /** What a learner submitted inside a course: Practice sets, lesson essays and speaking, topic, course and milestone tests. */
    List<Entry> findCourse(UUID userId, int limit, int offset);

    /** Free practice essays ({@code skill} WRITING) or free practice speaking ({@code skill} SPEAKING). */
    List<Entry> findFree(UUID userId, String skill, int limit, int offset);

    /** Submitted free practice sets on one knowledge point (kind {@code KP_PRACTICE}); names are not read here. */
    List<Entry> findKnowledgePractice(UUID userId, int limit, int offset);

    /** When the learner's own essay was submitted; empty when it is not theirs or does not exist. */
    Optional<Instant> essaySubmittedAt(UUID userId, UUID submissionId);

    /** For each of {@code knowledgePointIds} the learner practised freely since {@code since}: how often and the latest set. */
    List<PracticeTally> tallyKnowledgePractice(UUID userId, Collection<UUID> knowledgePointIds, Instant since);

    /**
     * One submission with enough of it to recognise it in a list and to open it. {@code kind} is {@code PRACTICE},
     * {@code WRITING}, {@code SPEAKING}, {@code TOPIC_TEST}, {@code COURSE_TEST}, {@code PRACTICE_TEST} or {@code KP_PRACTICE};
     * a field that does not apply to the kind is null. {@code id} is the id of the record: the attempt, the essay, the speaking
     * submission or the test assignment; {@code attemptId} is the attempt a result opens at. The knowledge point fields belong
     * to {@code KP_PRACTICE}; its code and name are filled from the catalog after reading, when the catalog answers.
     * For {@code SPEAKING}, {@code stem} is the title of the test kept when the submission was opened, and {@code partNos}
     * the parts of the test that were recorded (free practice only; null otherwise).
     */
    record Entry(String kind, UUID id, Instant submittedAt, String skill, String task, String stem, BigDecimal band,
                 Double percent, Integer correctCount, Integer totalCount, Boolean passed, String status, UUID lessonId,
                 UUID topicId, UUID courseId, UUID attemptId, UUID packageVersionId, Integer revisionNo,
                 UUID knowledgePointId, String knowledgePointCode, String knowledgePointName, List<Integer> partNos,
                 boolean awaitingExaminer) {

        public Entry {
            partNos = partNos == null ? null : List.copyOf(partNos);
        }

        public Entry(String kind, UUID id, Instant submittedAt, String skill, String task, String stem, BigDecimal band,
                     Double percent, Integer correctCount, Integer totalCount, Boolean passed, String status, UUID lessonId,
                     UUID topicId, UUID courseId, UUID attemptId, UUID packageVersionId, Integer revisionNo,
                     UUID knowledgePointId, String knowledgePointCode, String knowledgePointName, List<Integer> partNos) {
            this(kind, id, submittedAt, skill, task, stem, band, percent, correctCount, totalCount, passed, status, lessonId,
                    topicId, courseId, attemptId, packageVersionId, revisionNo, knowledgePointId, knowledgePointCode,
                    knowledgePointName, partNos, false);
        }

        /** A submission that is not about one knowledge point. */
        public Entry(String kind, UUID id, Instant submittedAt, String skill, String task, String stem, BigDecimal band,
                     Double percent, Integer correctCount, Integer totalCount, Boolean passed, String status, UUID lessonId,
                     UUID topicId, UUID courseId, UUID attemptId, UUID packageVersionId, Integer revisionNo) {
            this(kind, id, submittedAt, skill, task, stem, band, percent, correctCount, totalCount, passed, status, lessonId,
                    topicId, courseId, attemptId, packageVersionId, revisionNo, null, null, null, null);
        }

        /** A submission without parts of a Speaking test. */
        public Entry(String kind, UUID id, Instant submittedAt, String skill, String task, String stem, BigDecimal band,
                     Double percent, Integer correctCount, Integer totalCount, Boolean passed, String status, UUID lessonId,
                     UUID topicId, UUID courseId, UUID attemptId, UUID packageVersionId, Integer revisionNo,
                     UUID knowledgePointId, String knowledgePointCode, String knowledgePointName) {
            this(kind, id, submittedAt, skill, task, stem, band, percent, correctCount, totalCount, passed, status, lessonId,
                    topicId, courseId, attemptId, packageVersionId, revisionNo, knowledgePointId, knowledgePointCode,
                    knowledgePointName, null);
        }

        public Entry withKnowledgePointName(String code, String name) {
            return new Entry(kind, id, submittedAt, skill, task, stem, band, percent, correctCount, totalCount, passed, status,
                    lessonId, topicId, courseId, attemptId, packageVersionId, revisionNo, knowledgePointId, code, name,
                    partNos, awaitingExaminer);
        }
    }

    /** The free practice of one knowledge point: how many sets were submitted, and the latest of them. */
    record PracticeTally(UUID knowledgePointId, int attempts, UUID lastAttemptId, Instant lastSubmittedAt,
                         Integer lastCorrectCount, Integer lastTotalCount, Boolean lastPassed) {}
}
