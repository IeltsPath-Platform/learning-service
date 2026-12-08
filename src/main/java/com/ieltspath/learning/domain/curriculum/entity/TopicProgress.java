package com.ieltspath.learning.domain.curriculum.entity;

import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One topic in a learner's curriculum, changed only through {@code LearnerCurriculum}. {@code sequenceOrder} is the
 * Content order (null once Content removes the topic); {@code passedAt} is set once and never cleared.
 */
public final class TopicProgress {
    private final UUID topicId;
    private UUID courseId;
    private Integer sequenceOrder;
    private Instant passedAt;
    private Instant testedAt;
    private Double firstTestPercent;
    private Set<LearningSkill> skills;
    private boolean hasTopicTest;

    public TopicProgress(UUID topicId, Integer sequenceOrder, Instant passedAt) {
        this(topicId, null, sequenceOrder, passedAt, (LearningSkill) null, true);
    }

    public TopicProgress(UUID topicId, Integer sequenceOrder, Instant passedAt,
                         LearningSkill skill, boolean hasTopicTest) {
        this(topicId, null, sequenceOrder, passedAt, skill, hasTopicTest);
    }

    public TopicProgress(UUID topicId, UUID courseId, Integer sequenceOrder, Instant passedAt,
                         LearningSkill skill, boolean hasTopicTest) {
        this(topicId, courseId, sequenceOrder, passedAt, single(skill), hasTopicTest);
    }

    private TopicProgress(UUID topicId, UUID courseId, Integer sequenceOrder, Instant passedAt,
                          Set<LearningSkill> skills, boolean hasTopicTest) {
        this.topicId = Objects.requireNonNull(topicId, "topicId");
        this.courseId = courseId;
        this.sequenceOrder = sequenceOrder;
        this.passedAt = passedAt;
        this.skills = copy(skills);
        this.hasTopicTest = hasTopicTest;
    }

    /** A topic whose lessons teach {@code skills}; a topic of several skills has no single {@link #skill()}. */
    public static TopicProgress withSkills(UUID topicId, UUID courseId, Integer sequenceOrder, Instant passedAt,
                                           Set<LearningSkill> skills, boolean hasTopicTest) {
        return new TopicProgress(topicId, courseId, sequenceOrder, passedAt, skills, hasTopicTest);
    }

    /** As {@link #withSkills(UUID, UUID, Integer, Instant, Set, boolean)}, with the stored first topic test. */
    public static TopicProgress withSkills(UUID topicId, UUID courseId, Integer sequenceOrder, Instant passedAt,
                                           Set<LearningSkill> skills, boolean hasTopicTest, Instant testedAt,
                                           Double firstTestPercent) {
        TopicProgress topic = new TopicProgress(topicId, courseId, sequenceOrder, passedAt, skills, hasTopicTest);
        topic.testedAt = testedAt;
        topic.firstTestPercent = firstTestPercent;
        return topic;
    }

    public UUID topicId() { return topicId; }
    public UUID courseId() { return courseId; }
    public Integer sequenceOrder() { return sequenceOrder; }
    public Instant passedAt() { return passedAt; }
    /** When the learner first took the topic test, whatever the score; null before that. */
    public Instant testedAt() { return testedAt; }
    /** Percent (0-100) of the first topic test, the learner's mid-course score for the topic. */
    public Double firstTestPercent() { return firstTestPercent; }
    /** The learner is through the topic: it was passed, or its test was taken. Opens the next topic. */
    public boolean done() { return passedAt != null || testedAt != null; }
    /** The one skill of the topic, or null when it teaches none or several. */
    public LearningSkill skill() { return skills.size() == 1 ? skills.iterator().next() : null; }
    public Set<LearningSkill> skills() { return skills; }
    public boolean hasTopicTest() { return hasTopicTest; }

    public void order(Integer sequenceOrder) { this.sequenceOrder = sequenceOrder; }
    public void place(Integer sequenceOrder, LearningSkill skill, boolean hasTopicTest) {
        place(sequenceOrder, courseId, skill, hasTopicTest);
    }
    public void place(Integer sequenceOrder, UUID courseId, LearningSkill skill, boolean hasTopicTest) {
        place(sequenceOrder, courseId, single(skill), hasTopicTest);
    }
    public void place(Integer sequenceOrder, UUID courseId, Set<LearningSkill> skills, boolean hasTopicTest) {
        this.sequenceOrder = sequenceOrder;
        this.courseId = courseId;
        this.skills = copy(skills);
        this.hasTopicTest = hasTopicTest;
    }

    private static Set<LearningSkill> single(LearningSkill skill) {
        return skill == null ? Set.of() : Set.of(skill);
    }

    private static Set<LearningSkill> copy(Set<LearningSkill> skills) {
        EnumSet<LearningSkill> copy = EnumSet.noneOf(LearningSkill.class);
        if (skills != null) copy.addAll(skills);
        return Collections.unmodifiableSet(copy);
    }

    /** Records the first topic test; true when this call was that first test. Later tests change nothing. */
    public boolean recordFirstTest(Instant now, double percent) {
        if (testedAt != null) return false;
        testedAt = Objects.requireNonNull(now, "now");
        firstTestPercent = percent;
        return true;
    }

    public void updateFirstTestPercent(double percent) {
        if (testedAt == null || !Double.isFinite(percent) || percent < 0 || percent > 100) {
            throw new IllegalStateException("Chưa thể cập nhật điểm lần thi đầu của chủ đề.");
        }
        firstTestPercent = percent;
    }

    /** True when this call passed the topic; passing is one way, except for {@link #revokePass()}. */
    public boolean pass(Instant now) {
        if (passedAt != null) return false;
        passedAt = Objects.requireNonNull(now, "now");
        return true;
    }

    /**
     * Takes back a pass that came only from finishing the topic's lessons, because one of them was un-completed. A topic
     * with a test is finished by that test, so it keeps its pass. True when this call took the pass back.
     */
    public boolean revokePass() {
        if (passedAt == null || hasTopicTest || testedAt != null) return false;
        passedAt = null;
        return true;
    }
}
