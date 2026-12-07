package com.ieltspath.learning.domain.curriculum.aggregate;

import java.time.Instant;
import java.util.*;

/**
 * A learner's progress in one lesson: where Content places it, which exercise and writing blocks passed, and completion.
 * A block passes once and a lesson completes once and stays completed, unless a writing block that finished it is
 * revoked ({@link #unpassBlock}, {@link #uncomplete}).
 */
public final class LessonProgress {
    private final UUID userId;
    private final UUID lessonId;
    private UUID topicId;
    private int sortOrder;
    private List<UUID> knowledgePointIds;
    private final Set<UUID> passedBlockIds;
    private Instant completedAt;
    private final boolean grandfathered;

    private LessonProgress(UUID userId, UUID lessonId, UUID topicId, int sortOrder, List<UUID> knowledgePointIds,
                           Set<UUID> passedBlockIds, Instant completedAt, boolean grandfathered) {
        this.userId = Objects.requireNonNull(userId, "userId");
        this.lessonId = Objects.requireNonNull(lessonId, "lessonId");
        this.topicId = Objects.requireNonNull(topicId, "topicId");
        this.sortOrder = sortOrder;
        this.knowledgePointIds = List.copyOf(knowledgePointIds);
        this.passedBlockIds = new LinkedHashSet<>(passedBlockIds);
        this.completedAt = completedAt;
        this.grandfathered = grandfathered;
    }

    public static LessonProgress start(UUID userId, UUID lessonId, UUID topicId, int sortOrder,
                                       List<UUID> knowledgePointIds) {
        return new LessonProgress(userId, lessonId, topicId, sortOrder, knowledgePointIds, Set.of(), null, false);
    }

    public static LessonProgress restore(UUID userId, UUID lessonId, UUID topicId, int sortOrder,
                                         List<UUID> knowledgePointIds, Set<UUID> passedBlockIds, Instant completedAt) {
        return restore(userId, lessonId, topicId, sortOrder, knowledgePointIds, passedBlockIds, completedAt, false);
    }

    public static LessonProgress restore(UUID userId, UUID lessonId, UUID topicId, int sortOrder,
                                         List<UUID> knowledgePointIds, Set<UUID> passedBlockIds, Instant completedAt,
                                         boolean grandfathered) {
        return new LessonProgress(userId, lessonId, topicId, sortOrder, knowledgePointIds, passedBlockIds, completedAt,
                grandfathered);
    }

    /** Follows Content: the lesson's topic, order and knowledge points as Content currently has them. */
    public void place(UUID topicId, int sortOrder, List<UUID> knowledgePointIds) {
        this.topicId = Objects.requireNonNull(topicId, "topicId");
        this.sortOrder = sortOrder;
        this.knowledgePointIds = List.copyOf(knowledgePointIds);
    }

    /** True when this call passed the block. */
    public boolean passBlock(UUID blockId) {
        return passedBlockIds.add(Objects.requireNonNull(blockId, "blockId"));
    }

    /** True when this call completed the lesson; completion happens once. */
    public boolean complete(Instant now) {
        if (completedAt != null) return false;
        completedAt = Objects.requireNonNull(now, "now");
        return true;
    }

    /**
     * Takes a writing block back when the work that finished it no longer stands (an examiner review was cancelled or
     * closed). True when this call took it back.
     */
    public boolean unpassBlock(UUID blockId) {
        return passedBlockIds.remove(Objects.requireNonNull(blockId, "blockId"));
    }

    /** Takes the completion back; true when this call did. Only a revoked writing block does this. */
    public boolean uncomplete() {
        if (completedAt == null) return false;
        completedAt = null;
        return true;
    }

    public boolean hasPassed(UUID blockId) { return passedBlockIds.contains(blockId); }
    public boolean isCompleted() { return completedAt != null; }
    public boolean grandfathered() { return grandfathered; }

    public UUID userId() { return userId; }
    public UUID lessonId() { return lessonId; }
    public UUID topicId() { return topicId; }
    public int sortOrder() { return sortOrder; }
    public List<UUID> knowledgePointIds() { return knowledgePointIds; }
    public Set<UUID> passedBlockIds() { return Collections.unmodifiableSet(passedBlockIds); }
    public Instant completedAt() { return completedAt; }
}
