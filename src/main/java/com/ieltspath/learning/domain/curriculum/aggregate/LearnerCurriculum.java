package com.ieltspath.learning.domain.curriculum.aggregate;

import com.ieltspath.learning.domain.curriculum.entity.TopicProgress;
import com.ieltspath.learning.domain.curriculum.service.TopicStatusDeriver;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.time.Instant;
import java.util.*;

/**
 * A learner's ordered topics. Content decides the order; the learner finishes topics one way, by passing the topic test
 * or just taking it. The first unfinished topic of a course in order is IN_PROGRESS and the rest LOCKED
 * ({@link TopicStatusDeriver}): the first unfinished topic in each course skill is IN_PROGRESS, and the rest are LOCKED.
 * Topics outside courses share one sequence.
 */
public final class LearnerCurriculum {
    private static final TopicStatusDeriver STATUSES = new TopicStatusDeriver();

    private final UUID userId;
    private final Map<UUID, TopicProgress> topics = new LinkedHashMap<>();

    private LearnerCurriculum(UUID userId, Collection<TopicProgress> topics) {
        this.userId = Objects.requireNonNull(userId, "userId");
        topics.forEach(topic -> this.topics.put(topic.topicId(), topic));
    }

    public static LearnerCurriculum restore(UUID userId, Collection<TopicProgress> topics) {
        return new LearnerCurriculum(userId, topics);
    }

    public UUID userId() { return userId; }

    public List<TopicProgress> topics() { return List.copyOf(topics.values()); }

    /** Takes the Content order (1..n in list order). Topics Content no longer lists lose their order but keep a pass. */
    public void reorder(List<TopicPlacement> placements) {
        topics.values().forEach(topic -> topic.order(null));
        for (int index = 0; index < placements.size(); index++) {
            TopicPlacement placement = placements.get(index);
            topics.computeIfAbsent(placement.topicId(), id -> new TopicProgress(id, null, null))
                    .place(index + 1, placement.courseId(), placement.skills(), placement.hasTopicTest());
        }
    }

    public void reorder(Collection<UUID> orderedTopicIds) {
        reorder(orderedTopicIds.stream().map(id -> new TopicPlacement(id, null, Set.<LearningSkill>of(), true)).toList());
    }

    public record TopicPlacement(UUID topicId, UUID courseId, Set<LearningSkill> skills, boolean hasTopicTest) {
        public TopicPlacement {
            skills = skills == null ? Set.of() : Set.copyOf(skills);
        }
        public TopicPlacement(UUID topicId, UUID courseId, LearningSkill skill, boolean hasTopicTest) {
            this(topicId, courseId, skill == null ? Set.<LearningSkill>of() : Set.of(skill), hasTopicTest);
        }
        public TopicPlacement(UUID topicId, LearningSkill skill, boolean hasTopicTest) {
            this(topicId, null, skill, hasTopicTest);
        }
    }

    public Optional<TopicProgress> topic(UUID topicId) { return Optional.ofNullable(topics.get(topicId)); }

    /** True when this call passed the topic; a topic not in the curriculum yet is recorded without an order. */
    public boolean pass(UUID topicId, Instant now) {
        return topics.computeIfAbsent(topicId, id -> new TopicProgress(id, null, null)).pass(now);
    }

    /** True when this call took back the topic's pass (see {@link TopicProgress#revokePass()}). */
    public boolean revokePass(UUID topicId) {
        TopicProgress topic = topics.get(topicId);
        return topic != null && topic.revokePass();
    }

    /**
     * The learner took the topic test: the first one counts as the mid-course score and finishes the topic, whatever the
     * percent. True when this call was that first test.
     */
    public boolean recordFirstTest(UUID topicId, Instant now, double percent) {
        return topics.computeIfAbsent(topicId, id -> new TopicProgress(id, null, null)).recordFirstTest(now, percent);
    }

    public Map<UUID, TopicStatus> statuses() { return STATUSES.derive(topics()); }

    public void updateFirstTestPercent(UUID topicId, double percent) {
        TopicProgress topic = topics.get(topicId);
        if (topic == null) throw new IllegalStateException("Không tìm thấy chủ đề để cập nhật điểm.");
        topic.updateFirstTestPercent(percent);
    }

    public TopicStatus status(UUID topicId) { return statuses().getOrDefault(topicId, TopicStatus.LOCKED); }
}
