package com.ieltspath.learning.application.writing.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What Learning kept of the graded essays of Assessment tests (placement, topic, course, official practice), and the
 * link from such an essay to the mastery evidence its test result wrote.
 */
public interface AssessmentEssayLookup {
    /**
     * The learner's essay with this attempt item id, graded or not yet; empty when the learner has no such essay.
     * {@code gradedItemJson} is the stored grading of the essay, null while there is no answer for it, and
     * {@code completedAt} is when the grading finished, null while it has not.
     */
    Optional<EssayRecord> find(UUID userId, UUID attemptItemId);

    /**
     * How the evidence of the item that answered {@code questionVersionId} in the attempt is identified; empty when
     * the attempt's result was never applied.
     */
    Optional<EvidenceKey> findEvidenceKey(UUID userId, UUID attemptId, UUID questionVersionId);

    /**
     * The question versions of the essays of this test attempt Learning knows, which is how the essay items of a test
     * result are told from its other items; empty when none was sent to be graded.
     */
    Set<UUID> essayQuestionVersions(UUID userId, UUID attemptId);

    /** The stored outcome of each essay of the attempt that has one, as JSON, in the order of the test. */
    List<String> results(UUID userId, UUID attemptId);

    record EssayRecord(UUID attemptId, UUID questionVersionId, String stem, String jobStatus, String gradedItemJson,
                       Instant completedAt) {
        public EssayRecord(UUID attemptId, UUID questionVersionId, String stem, String jobStatus,
                           String gradedItemJson) {
            this(attemptId, questionVersionId, stem, jobStatus, gradedItemJson, null);
        }
    }

    /** {@code resultId} is null for a result applied before Learning kept it; its evidence cannot be told apart. */
    record EvidenceKey(int resultVersion, UUID resultId, UUID itemResultId, List<UUID> knowledgePointIds) {
        public EvidenceKey {
            knowledgePointIds = List.copyOf(knowledgePointIds);
        }
    }
}
