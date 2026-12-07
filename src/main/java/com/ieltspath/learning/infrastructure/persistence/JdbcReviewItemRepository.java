package com.ieltspath.learning.infrastructure.persistence;

import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.service.ReviewRule.ReviewCandidate;
import com.ieltspath.learning.domain.review.vo.BlockingReviewSummary;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.review.vo.PracticeReviewCandidate;
import com.ieltspath.learning.domain.review.vo.PracticeReviewState;
import com.ieltspath.learning.domain.review.vo.PromotedReview;
import com.ieltspath.learning.domain.review.vo.ReviewListEntry;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.review.vo.TheoryReason;
import com.ieltspath.learning.domain.review.vo.TopicReviewSnapshot;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.vo.FailedWritingCriterion;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.*;

@Repository
public class JdbcReviewItemRepository implements ReviewItemRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcReviewItemRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ReviewItem> findOwned(UUID userId, UUID reviewId) {
        return jdbc.query("""
                SELECT r.id, r.knowledge_point_id, r.lesson_id, r.status, r.skill, r.stage, r.theory_reason,
                r.theory_completed_count, r.trigger_kind, r.blocking, r.unblocked_at IS NOT NULL AS unblocked,
                s.id AS set_id, s.package_id, s.package_version_id,
                (SELECT count(*) FROM review_sets f WHERE f.review_item_id = r.id AND f.passed = FALSE
                    AND f.submitted_at IS NOT NULL
                    AND (r.failures_counted_from IS NULL OR f.submitted_at > r.failures_counted_from)) AS failed_sets
                FROM review_items r
                LEFT JOIN review_sets s ON s.review_item_id = r.id AND s.submitted_at IS NULL
                WHERE r.id = :reviewId AND r.user_id = :userId
                """, Map.of("reviewId", reviewId, "userId", userId), (row, index) -> {
            UUID setId = row.getObject("set_id", UUID.class);
            ReviewSet open = setId == null ? null : new ReviewSet(setId, row.getObject("package_id", UUID.class),
                    row.getObject("package_version_id", UUID.class));
            return ReviewItem.restore(row.getObject("id", UUID.class), userId,
                    row.getObject("knowledge_point_id", UUID.class), row.getObject("lesson_id", UUID.class),
                    ReviewStatus.valueOf(row.getString("status")), open, row.getInt("failed_sets"),
                    row.getString("skill") == null ? null : LearningSkill.valueOf(row.getString("skill")),
                    ReviewStage.valueOf(row.getString("stage")),
                    row.getString("theory_reason") == null ? null : TheoryReason.valueOf(row.getString("theory_reason")),
                    row.getInt("theory_completed_count"), row.getString("trigger_kind"), row.getBoolean("blocking"),
                    row.getBoolean("unblocked"));
        }).stream().findFirst();
    }

    @Override
    public List<PendingReview> findPending(UUID userId) {
        return jdbc.query("""
                SELECT id, lesson_id, knowledge_point_id, skill, blocking, trigger_kind,
                       unblocked_at IS NOT NULL AS unblocked
                FROM review_items
                WHERE user_id = :userId AND status = 'PENDING' ORDER BY created_at, id
                """, Map.of("userId", userId), (row, index) -> new PendingReview(row.getObject("id", UUID.class),
                row.getObject("lesson_id", UUID.class), row.getObject("knowledge_point_id", UUID.class),
                row.getString("skill") == null ? null : LearningSkill.valueOf(row.getString("skill")),
                row.getBoolean("blocking"), row.getString("trigger_kind"), row.getBoolean("unblocked")));
    }

    @Override
    public Map<UUID, BlockingReviewSummary> findBlockingByPoint(UUID userId, Collection<UUID> knowledgePointIds) {
        if (knowledgePointIds.isEmpty()) return Map.of();
        // One row per point: its PENDING review when it has one (there can be only one), else the latest finished one.
        List<BlockingReviewSummary> rows = jdbc.query("""
                SELECT DISTINCT ON (r.knowledge_point_id)
                       r.id, r.knowledge_point_id, r.lesson_id, r.status, r.created_at, r.done_at,
                       (SELECT count(*) FROM review_sets c WHERE c.review_item_id = r.id AND c.submitted_at IS NOT NULL) AS sets_answered,
                       latest.correct_count, latest.total_count
                FROM review_items r
                LEFT JOIN LATERAL (
                    SELECT s.correct_count, s.total_count FROM review_sets s
                    WHERE s.review_item_id = r.id AND s.submitted_at IS NOT NULL
                    ORDER BY s.submitted_at DESC LIMIT 1
                ) latest ON TRUE
                WHERE r.user_id = :userId AND r.blocking AND r.knowledge_point_id IN (:ids)
                ORDER BY r.knowledge_point_id, (r.status = 'PENDING') DESC, r.created_at DESC, r.id
                """, Map.of("userId", userId, "ids", knowledgePointIds), (row, index) -> {
            var doneAt = row.getTimestamp("done_at");
            int correct = row.getInt("correct_count");
            Integer lastCorrect = row.wasNull() ? null : correct;
            int total = row.getInt("total_count");
            Integer lastTotal = row.wasNull() ? null : total;
            return new BlockingReviewSummary(row.getObject("id", UUID.class),
                    row.getObject("knowledge_point_id", UUID.class), row.getObject("lesson_id", UUID.class),
                    ReviewStatus.valueOf(row.getString("status")), row.getTimestamp("created_at").toInstant(),
                    doneAt == null ? null : doneAt.toInstant(), row.getInt("sets_answered"), lastCorrect, lastTotal);
        });
        Map<UUID, BlockingReviewSummary> byPoint = new HashMap<>();
        for (BlockingReviewSummary row : rows) byPoint.put(row.knowledgePointId(), row);
        return byPoint;
    }

    @Override
    public List<PracticeReviewState> findPracticeByLessons(UUID userId, Collection<UUID> lessonIds) {
        if (lessonIds.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT lesson_id, knowledge_point_id, status, skill, blocking, unblocked_at IS NOT NULL AS unblocked
                FROM review_items
                WHERE user_id = :userId AND lesson_id IN (:lessonIds) AND trigger_kind = 'PRACTICE'
                """, Map.of("userId", userId, "lessonIds", lessonIds), (row, index) ->
                new PracticeReviewState(row.getObject("lesson_id", UUID.class),
                        row.getObject("knowledge_point_id", UUID.class),
                        ReviewStatus.valueOf(row.getString("status")), skill(row.getString("skill")),
                        row.getBoolean("blocking"), row.getBoolean("unblocked")));
    }

    @Override
    public TopicReviewSnapshot findForTopic(UUID userId, Collection<UUID> lessonIds) {
        List<PendingReview> pending = new ArrayList<>();
        List<PracticeReviewState> practice = new ArrayList<>();
        if (lessonIds.isEmpty()) return new TopicReviewSnapshot(findPending(userId), List.of());
        jdbc.query("""
                SELECT id, lesson_id, knowledge_point_id, status, skill, trigger_kind, blocking,
                       unblocked_at IS NOT NULL AS unblocked
                FROM review_items
                WHERE user_id = :userId
                  AND (status = 'PENDING' OR (lesson_id IN (:lessonIds) AND trigger_kind = 'PRACTICE'))
                ORDER BY created_at, id
                """, Map.of("userId", userId, "lessonIds", lessonIds), (RowCallbackHandler) row -> {
            UUID lessonId = row.getObject("lesson_id", UUID.class);
            UUID kpId = row.getObject("knowledge_point_id", UUID.class);
            ReviewStatus status = ReviewStatus.valueOf(row.getString("status"));
            LearningSkill skill = skill(row.getString("skill"));
            if (status == ReviewStatus.PENDING) pending.add(new PendingReview(row.getObject("id", UUID.class),
                    lessonId, kpId, skill, row.getBoolean("blocking"), row.getString("trigger_kind")));
            if ("PRACTICE".equals(row.getString("trigger_kind")) && lessonIds.contains(lessonId)) {
                practice.add(new PracticeReviewState(lessonId, kpId, status, skill, row.getBoolean("blocking"),
                        row.getBoolean("unblocked")));
            }
        });
        return new TopicReviewSnapshot(List.copyOf(pending), List.copyOf(practice));
    }

    private static LearningSkill skill(String value) {
        return value == null ? null : LearningSkill.valueOf(value);
    }

    @Override
    public void insertPracticePending(UUID userId, List<PracticeReviewCandidate> candidates) {
        if (candidates.isEmpty()) return;
        jdbc.getJdbcOperations().batchUpdate("""
                INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill,
                                          trigger_kind, source_attempt_id, stage, theory_reason, blocking)
                VALUES (?, ?, ?, ?, 'PENDING', ?, 'PRACTICE', ?, ?, ?, ?)
                ON CONFLICT (user_id, knowledge_point_id) WHERE status = 'PENDING' DO NOTHING
                """, candidates, candidates.size(), (statement, review) -> {
            statement.setObject(1, review.reviewId());
            statement.setObject(2, userId);
            statement.setObject(3, review.knowledgePointId());
            statement.setObject(4, review.lessonId());
            statement.setString(5, review.skill().name());
            statement.setObject(6, review.sourceAttemptId());
            statement.setString(7, review.stage().name());
            statement.setString(8, review.theoryReason() == null ? null : review.theoryReason().name());
            statement.setBoolean(9, review.blocking());
        });
    }

    @Override
    public List<ReviewListEntry> list(UUID userId, ReviewStatus status, LearningSkill skill, int limit) {
        Map<String, Object> params = new HashMap<>();
        params.put("userId", userId);
        params.put("status", status.name());
        params.put("skill", skill == null ? null : skill.name());
        params.put("limit", limit);
        return jdbc.query("""
                SELECT r.id, r.knowledge_point_id, r.lesson_id, r.skill, r.stage, r.created_at, a.package_id,
                       r.blocking
                FROM review_items r LEFT JOIN practice_attempts a ON a.id = r.source_attempt_id
                WHERE r.user_id = :userId AND r.status = :status
                  AND (CAST(:skill AS varchar) IS NULL OR r.skill = :skill OR r.skill IS NULL)
                ORDER BY r.created_at, r.id LIMIT :limit
                """, params, (row, index) -> new ReviewListEntry(row.getObject("id", UUID.class),
                row.getObject("knowledge_point_id", UUID.class), row.getObject("lesson_id", UUID.class),
                row.getString("skill") == null ? null : LearningSkill.valueOf(row.getString("skill")),
                ReviewStage.valueOf(row.getString("stage")), row.getTimestamp("created_at").toInstant(),
                row.getObject("package_id", UUID.class), row.getBoolean("blocking")));
    }

    @Override
    public void backfillMissingSkill(UUID userId) {
        // Keyed by KP, not lesson: a review can point at a lesson the learner has never opened (moved demo essays).
        jdbc.update("""
                UPDATE review_items r SET skill = c.skill
                FROM knowledge_point_catalog c
                WHERE r.user_id = :userId AND r.skill IS NULL
                  AND c.kp_id = r.knowledge_point_id AND c.skill IS NOT NULL
                """, Map.of("userId", userId));
    }

    @Override
    public void insertPending(UUID userId, List<ReviewCandidate> candidates) {
        insertPending(userId, candidates, true, "ASSESSMENT");
    }

    @Override
    public void insertPending(UUID userId, List<ReviewCandidate> candidates, boolean blocking, String triggerKind) {
        insertPending(userId, candidates, blocking, triggerKind, null);
    }

    @Override
    public void insertPending(UUID userId, List<ReviewCandidate> candidates, boolean blocking, String triggerKind,
                              UUID sourceAttemptId) {
        if (candidates.isEmpty()) return;
        jdbc.getJdbcOperations().batchUpdate("""
                INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind,
                                          blocking, source_attempt_id)
                VALUES (?, ?, ?, ?, 'PENDING', ?, ?, ?, ?)
                ON CONFLICT (user_id, knowledge_point_id) WHERE status = 'PENDING' DO NOTHING
                """, candidates, candidates.size(), (statement, review) -> {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, userId);
            statement.setObject(3, review.knowledgePointId());
            statement.setObject(4, review.lessonId());
            statement.setString(5, review.skill() == null ? null : review.skill().name());
            statement.setString(6, triggerKind);
            statement.setBoolean(7, blocking);
            statement.setObject(8, sourceAttemptId);
        });
    }

    @Override
    public void promoteToBlocking(UUID userId, Collection<UUID> knowledgePointIds, String triggerKind) {
        if (knowledgePointIds.isEmpty()) return;
        jdbc.update("""
                UPDATE review_items SET blocking = TRUE, trigger_kind = :triggerKind,
                    failures_counted_from = clock_timestamp(), stage = 'PRACTICE', theory_reason = NULL, unblocked_at = NULL
                WHERE user_id = :userId AND status = 'PENDING' AND blocking = FALSE
                  AND knowledge_point_id IN (:kpIds)
                """, Map.of("userId", userId, "triggerKind", triggerKind, "kpIds", knowledgePointIds));
    }

    @Override
    public List<PromotedReview> promoteSuggestionsToBlocking(UUID userId, Collection<UUID> knowledgePointIds) {
        if (knowledgePointIds.isEmpty()) return List.of();
        return jdbc.query("""
                UPDATE review_items SET blocking = TRUE, failures_counted_from = clock_timestamp(),
                    stage = 'PRACTICE', theory_reason = NULL, unblocked_at = NULL
                WHERE user_id = :userId AND status = 'PENDING' AND blocking = FALSE
                  AND trigger_kind IN ('PRACTICE', 'ERROR_PATTERN') AND knowledge_point_id IN (:kpIds)
                RETURNING id, knowledge_point_id, stage
                """, Map.of("userId", userId, "kpIds", knowledgePointIds), (row, index) -> new PromotedReview(
                row.getObject("id", UUID.class), row.getObject("knowledge_point_id", UUID.class),
                ReviewStage.valueOf(row.getString("stage"))));
    }

    @Override
    public List<PromotedReview> promoteCriterionReviewsToBlocking(UUID userId, Collection<UUID> knowledgePointIds,
                                                                  UUID gradedSubmissionId) {
        if (knowledgePointIds.isEmpty()) return List.of();
        Map<String, Object> params = new HashMap<>();
        params.put("userId", userId);
        params.put("kpIds", knowledgePointIds);
        params.put("submissionId", gradedSubmissionId);
        // IS DISTINCT FROM keeps a review whose essay is unknown (NULL) promotable, as it was before essays were recorded.
        return jdbc.query("""
                UPDATE review_items SET blocking = TRUE, failures_counted_from = clock_timestamp(),
                    stage = 'PRACTICE', theory_reason = NULL, unblocked_at = NULL
                WHERE user_id = :userId AND status = 'PENDING' AND blocking = FALSE
                  AND trigger_kind = 'WRITING_CRITERION'
                  AND (knowledge_point_id IN (:kpIds) OR criterion_knowledge_point_id IN (:kpIds))
                  AND source_submission_id IS DISTINCT FROM :submissionId
                RETURNING id, knowledge_point_id, stage
                """, params, (row, index) -> new PromotedReview(
                row.getObject("id", UUID.class), row.getObject("knowledge_point_id", UUID.class),
                ReviewStage.valueOf(row.getString("stage"))));
    }

    @Override
    public void closeOptionalCriterionReviews(UUID userId, Collection<UUID> knowledgePointIds) {
        if (knowledgePointIds.isEmpty()) return;
        jdbc.update("""
                UPDATE review_items SET status = 'DONE', done_at = now()
                WHERE user_id = :userId AND status = 'PENDING' AND blocking = FALSE
                  AND trigger_kind = 'WRITING_CRITERION'
                  AND (knowledge_point_id IN (:kpIds) OR criterion_knowledge_point_id IN (:kpIds))
                """, Map.of("userId", userId, "kpIds", knowledgePointIds));
    }

    @Override
    public int cancelOptionalCriterionReviewsFrom(UUID userId, UUID submissionId) {
        return jdbc.update("""
                UPDATE review_items SET status = 'CANCELLED', done_at = clock_timestamp()
                WHERE user_id = :userId AND status = 'PENDING' AND blocking = FALSE
                  AND trigger_kind IN ('WRITING_CRITERION', 'SPEAKING_CRITERION')
                  AND source_submission_id = :submissionId
                """, Map.of("userId", userId, "submissionId", submissionId));
    }

    @Override
    public int cancelOptionalErrorPatternReviewsFrom(UUID userId, UUID practiceAttemptId,
                                                     Collection<UUID> parentKnowledgePointIds) {
        if (parentKnowledgePointIds.isEmpty()) return 0;
        return jdbc.update("""
                UPDATE review_items SET status = 'CANCELLED', done_at = clock_timestamp()
                WHERE user_id = :userId AND status = 'PENDING' AND blocking = FALSE AND trigger_kind = 'ERROR_PATTERN'
                  AND source_attempt_id = :attemptId AND knowledge_point_id IN (:kpIds)
                """, Map.of("userId", userId, "attemptId", practiceAttemptId, "kpIds", parentKnowledgePointIds));
    }

    @Override
    public List<UUID> releaseBlockingPracticeReviews(UUID userId, UUID practiceAttemptId,
                                                     Collection<UUID> knowledgePointIds) {
        if (knowledgePointIds.isEmpty()) return List.of();
        // The columns ReviewItem#release changes, written as save() writes them for a review that just became unblocked.
        List<UUID> released = jdbc.queryForList("""
                UPDATE review_items SET blocking = FALSE, unblocked_at = clock_timestamp(), stage = 'PRACTICE',
                    theory_reason = NULL
                WHERE user_id = :userId AND status = 'PENDING' AND blocking = TRUE AND trigger_kind = 'PRACTICE'
                  AND source_attempt_id = :attemptId AND knowledge_point_id IN (:kpIds)
                RETURNING id
                """, Map.of("userId", userId, "attemptId", practiceAttemptId, "kpIds", knowledgePointIds), UUID.class);
        releaseWaiting(released);
        return released;
    }

    /** Reviews that waited for these (a diagnosis made the root wait for its prerequisites) no longer do. */
    private void releaseWaiting(Collection<UUID> reviewIds) {
        if (reviewIds.isEmpty()) return;
        jdbc.getJdbcOperations().update("""
                UPDATE review_items
                SET waiting_on_review_ids = ARRAY(SELECT waited FROM unnest(waiting_on_review_ids) AS waited
                                                  WHERE waited <> ALL (CAST(? AS uuid[])))
                WHERE waiting_on_review_ids && CAST(? AS uuid[])
                """, statement -> {
            statement.setArray(1, JdbcKnowledgeEvidenceRepository.uuidArray(statement.getConnection(), reviewIds));
            statement.setArray(2, JdbcKnowledgeEvidenceRepository.uuidArray(statement.getConnection(), reviewIds));
        });
    }

    @Override
    public void insertCriterionPending(UUID userId, UUID lessonId, LearningSkill skill, String triggerKind,
                                       Collection<FailedWritingCriterion> criteria) {
        if (criteria.isEmpty()) return;
        jdbc.getJdbcOperations().batchUpdate("""
                INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind,
                                          blocking, source_submission_id, criterion_knowledge_point_id)
                SELECT CAST(? AS uuid), CAST(? AS uuid), CAST(? AS uuid), CAST(? AS uuid), 'PENDING', CAST(? AS varchar),
                       CAST(? AS varchar), FALSE, CAST(? AS uuid), CAST(? AS uuid)
                WHERE NOT EXISTS (
                    SELECT 1 FROM review_items waiting
                    WHERE waiting.user_id = ? AND waiting.status = 'PENDING' AND waiting.trigger_kind = ?
                      AND (waiting.knowledge_point_id = ? OR waiting.criterion_knowledge_point_id = ?))
                ON CONFLICT (user_id, knowledge_point_id) WHERE status = 'PENDING' DO NOTHING
                """, criteria, criteria.size(), (statement, criterion) -> {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, userId);
            statement.setObject(3, criterion.practisedPoint());
            statement.setObject(4, lessonId);
            statement.setString(5, skill.name());
            statement.setString(6, triggerKind);
            statement.setObject(7, criterion.sourceSubmissionId());
            statement.setObject(8, criterion.knowledgePointId());
            statement.setObject(9, userId);
            statement.setString(10, triggerKind);
            statement.setObject(11, criterion.knowledgePointId());
            statement.setObject(12, criterion.knowledgePointId());
        });
    }

    @Override
    public boolean insertOptional(UUID userId, UUID reviewId, UUID knowledgePointId, UUID lessonId,
                                  LearningSkill skill, String triggerKind) {
        Map<String, Object> params = new HashMap<>();
        params.put("id", reviewId);
        params.put("userId", userId);
        params.put("kpId", knowledgePointId);
        params.put("lessonId", lessonId);
        params.put("skill", skill == null ? null : skill.name());
        params.put("triggerKind", triggerKind);
        return jdbc.update("""
                INSERT INTO review_items (id, user_id, knowledge_point_id, lesson_id, status, skill, trigger_kind,
                                          blocking)
                VALUES (:id, :userId, :kpId, :lessonId, 'PENDING', :skill, :triggerKind, FALSE)
                ON CONFLICT (user_id, knowledge_point_id) WHERE status = 'PENDING' DO NOTHING
                """, params) == 1;
    }

    @Override
    public Optional<UUID> sourceSubmissionOf(UUID userId, UUID reviewId) {
        return jdbc.queryForList("""
                SELECT source_submission_id FROM review_items
                WHERE id = :reviewId AND user_id = :userId AND source_submission_id IS NOT NULL
                """, Map.of("reviewId", reviewId, "userId", userId), UUID.class).stream().findFirst();
    }

    @Override
    public Optional<UUID> lessonOfOpenWritingSet(UUID userId, UUID packageId) {
        return jdbc.queryForList("""
                SELECT r.lesson_id FROM review_items r
                JOIN review_sets s ON s.review_item_id = r.id AND s.submitted_at IS NULL
                WHERE r.user_id = :userId AND r.status = 'PENDING' AND r.trigger_kind = 'WRITING_CRITERION'
                  AND s.package_id = :packageId
                """, Map.of("userId", userId, "packageId", packageId), UUID.class).stream().findFirst();
    }

    /** Called once per loaded review: inserts the set it assigned, closes the set it answered, then the status. */
    @Override
    public void save(ReviewItem review) {
        review.assignedSet().ifPresent(set -> jdbc.update("""
                INSERT INTO review_sets (id, review_item_id, user_id, package_id, package_version_id, assigned_at)
                VALUES (:id, :reviewId, :userId, :packageId, :versionId, clock_timestamp())
                """, Map.of("id", set.id(), "reviewId", review.id(), "userId", review.userId(),
                "packageId", set.packageId(), "versionId", set.packageVersionId())));
        review.answeredSet().ifPresent(set -> jdbc.update("""
                UPDATE review_sets SET submitted_at = clock_timestamp(), passed = :passed, request_id = :requestId,
                correct_count = :correct, total_count = :total
                WHERE id = :setId AND submitted_at IS NULL
                """, Map.of("setId", set.id(), "passed", set.passed(), "requestId", set.requestId(),
                "correct", set.correct(), "total", set.total())));
        Map<String, Object> state = new HashMap<>();
        state.put("reviewId", review.id());
        state.put("status", review.status().name());
        state.put("stage", review.stage().name());
        state.put("reason", review.theoryReason() == null ? null : review.theoryReason().name());
        state.put("theoryCount", review.theoryCompletedCount());
        state.put("blocking", review.blocking());
        state.put("justUnblocked", review.justUnblocked());
        jdbc.update("""
                UPDATE review_items SET status = :status, stage = :stage, theory_reason = :reason,
                theory_completed_count = :theoryCount, blocking = :blocking,
                unblocked_at = CASE WHEN :justUnblocked THEN clock_timestamp() ELSE unblocked_at END,
                done_at = CASE WHEN :status = 'PENDING' THEN NULL ELSE clock_timestamp() END
                WHERE id = :reviewId AND status = 'PENDING'
                """, state);
        if (review.justUnblocked()) releaseWaiting(List.of(review.id()));
    }

    @Override
    public void deleteOpenSet(UUID userId, UUID reviewId, UUID setId) {
        int deleted = jdbc.update("""
                DELETE FROM review_sets
                WHERE id = :setId AND user_id = :userId AND review_item_id = :reviewId
                  AND submitted_at IS NULL
                """, Map.of("setId", setId, "userId", userId, "reviewId", reviewId));
        if (deleted != 1) throw new IllegalStateException("Review set changed while replacing it");
    }

    @Override
    public List<UUID> assignedPackageIds(UUID userId) {
        return jdbc.queryForList("""
                SELECT package_id FROM review_sets WHERE user_id = :userId
                UNION
                SELECT p.package_id FROM diagnostic_probes p JOIN diagnostic_sessions s ON s.id = p.session_id
                WHERE s.user_id = :userId AND p.package_id IS NOT NULL
                """, Map.of("userId", userId), UUID.class);
    }
}
