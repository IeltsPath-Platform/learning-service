package com.ieltspath.learning.application.curriculum.usecase;

import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.curriculum.result.TopicResult;
import com.ieltspath.learning.application.curriculum.service.TopicCompletion;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.domain.curriculum.aggregate.LearnerCurriculum.TopicPlacement;
import com.ieltspath.learning.domain.curriculum.aggregate.LearnerCurriculum;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.curriculum.repository.LessonProgressRepository;
import com.ieltspath.learning.domain.curriculum.vo.TopicStatus;
import com.ieltspath.learning.domain.mastery.repository.KnowledgePointCatalogRepository;
import com.ieltspath.learning.domain.mastery.vo.KnowledgePointCatalogEntry;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Takes the topic order and knowledge point catalog from Content and returns the learner's topics with status. */
@Service
public class RefreshLearningTopicsUseCase {
    private final CurriculumContent content;
    private final LearnerLock lock;
    private final LearnerCurriculumRepository curricula;
    private final KnowledgePointCatalogRepository catalog;
    private final LessonProgressRepository lessons;
    private final ReviewItemRepository reviews;
    private final TopicCompletion topicCompletion;
    private final TransactionTemplate transaction;

    public RefreshLearningTopicsUseCase(CurriculumContent content, LearnerLock lock,
                                        LearnerCurriculumRepository curricula, KnowledgePointCatalogRepository catalog,
                                        LessonProgressRepository lessons, ReviewItemRepository reviews,
                                        TopicCompletion topicCompletion,
                                        PlatformTransactionManager transactionManager) {
        this.content = content;
        this.lock = lock;
        this.curricula = curricula;
        this.catalog = catalog;
        this.lessons = lessons;
        this.reviews = reviews;
        this.topicCompletion = topicCompletion;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** The topic order from Content. An HTTP call: make it with no transaction and no learner lock held. */
    public List<LearningContentClient.Topic> fetchSequence() {
        var sequence = content.getTopicSequence(true);
        // Clients that predate the error-trap flag and test doubles still provide the legacy sequence.
        if (sequence == null || sequence.isEmpty()) sequence = content.getTopicSequence();
        return sequence;
    }

    /**
     * Reads the topic order, then applies it for the learner, in the caller's transaction or its own. The read is made
     * before this method opens a transaction; a caller that already holds one should read first with {@link #fetchSequence}
     * and call {@link #apply}.
     */
    public List<TopicResult> execute(UUID userId) {
        var sequence = fetchSequence();
        var topics = transaction.execute(status -> apply(userId, sequence));
        if (!passTopicsLeftWithoutTest(userId, topics)) return topics;
        return transaction.execute(status -> apply(userId, sequence));
    }

    /**
     * A topic whose test was withdrawn after the learner finished its lessons is passed by those lessons, but no lesson
     * is left to complete that would record it, so it is checked when the topics are read. The lessons are read from
     * Content before the learner lock is taken. True when a topic was checked.
     */
    private boolean passTopicsLeftWithoutTest(UUID userId, List<TopicResult> topics) {
        var finished = topics.stream()
                .filter(topic -> !topic.hasTopicTest() && topic.status() == TopicStatus.IN_PROGRESS
                        && topic.completedLessonCount() > 0
                        && topic.completedLessonCount() >= topic.totalLessonCount())
                .toList();
        for (TopicResult topic : finished) {
            var published = content.getTopicLessons(topic.topicId());
            transaction.executeWithoutResult(status -> {
                lock.lock(userId);
                topicCompletion.onLessonCompleted(userId, topic.topicId(), published);
            });
        }
        return !finished.isEmpty();
    }

    /** Applies a topic order read from Content to the learner's curriculum; database work only, under the learner lock. */
    @Transactional
    public List<TopicResult> apply(UUID userId, List<LearningContentClient.Topic> sequence) {
        lock.lock(userId);
        var topics = sequence
                .stream()
                .filter(topic -> Boolean.TRUE.equals(topic.active()))
                .filter(topic -> topic.course() == null || Boolean.TRUE.equals(topic.course().active()))
                .sorted(Comparator.comparing((LearningContentClient.Topic topic) ->
                                topic.course() == null ? null : topic.course().bandLevel(),
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(topic -> topic.requiredFeatureKey() == null ? 0 : 1)
                        .thenComparingInt(LearningContentClient.Topic::sortOrder)
                        .thenComparing(topic -> topic.topicId().toString()))
                .toList();
        List<KnowledgePointCatalogEntry> entries = new ArrayList<>();
        for (var topic : topics) {
            for (var kp : topic.knowledgePoints()) {
                LearningSkill skill = skillOf(kp.skill(), topic.skill());
                entries.add(new KnowledgePointCatalogEntry(kp.id(), topic.topicId(), kp.hasPracticeSet(), skill,
                        topic.course() == null ? null : topic.course().bandLevel(), kp.parentKnowledgePointId(),
                        kp.errorCode()));
            }
        }
        LearnerCurriculum curriculum = curricula.find(userId);
        curriculum.reorder(topics.stream().map(topic -> new TopicPlacement(
                topic.topicId(), topic.course() == null ? null : topic.course().courseId(),
                topic.skills(), topic.hasTopicTest())).toList());
        curricula.save(curriculum);
        catalog.upsert(entries);
        reviews.backfillMissingSkill(userId);
        var statuses = curriculum.statuses();
        var counts = lessons.completedCountsByTopic(userId);
        List<TopicResult> results = new ArrayList<>();
        for (int index = 0; index < topics.size(); index++) {
            var topic = topics.get(index);
            results.add(new TopicResult(topic.topicId(), topic.code(), topic.name(), index + 1,
                    statuses.get(topic.topicId()), counts.getOrDefault(topic.topicId(), 0),
                    topic.requiredFeatureKey(), topic.skill(), topic.hasTopicTest(), topic.course() == null ? null
                            : new TopicResult.Course(topic.course().courseId(), topic.course().code(),
                            topic.course().name(), topic.course().bandLevel(), topic.course().coverImageUrl(),
                            topic.course().description(), topic.course().skillUnlockPoints(),
                            topic.course().comboUnlockPoints(), Set.copyOf(topic.course().availableSkills()),
                            topic.course().bannerImageUrl()),
                    topic.course() != null && topic.course().hasCourseTest(), topic.skills(), topic.lessonCount(),
                    topic.description()));
        }
        return List.copyOf(results);
    }

    /**
     * The skill a knowledge point is practised in. Content marks a point that belongs to no single skill (grammar, for
     * one) with {@code ALL}, or leaves it empty; such a point takes the skill of the topic that holds it.
     */
    static LearningSkill skillOf(String knowledgePointSkill, LearningSkill topicSkill) {
        if (knowledgePointSkill == null || knowledgePointSkill.isBlank() || "ALL".equals(knowledgePointSkill)) {
            return topicSkill;
        }
        return LearningSkill.valueOf(knowledgePointSkill);
    }
}
