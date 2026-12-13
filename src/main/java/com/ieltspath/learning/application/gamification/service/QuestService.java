package com.ieltspath.learning.application.gamification.service;

import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.TopicCatalog;
import com.ieltspath.learning.domain.gamification.repository.QuestRepository.NewQuest;
import com.ieltspath.learning.domain.gamification.repository.QuestRepository.Quest;
import com.ieltspath.learning.domain.gamification.repository.QuestRepository;
import com.ieltspath.learning.domain.gamification.service.QuestRules.Candidate;
import com.ieltspath.learning.domain.gamification.service.QuestRules.Params;
import com.ieltspath.learning.domain.gamification.service.QuestRules.Spec;
import com.ieltspath.learning.domain.gamification.service.QuestRules.Type;
import com.ieltspath.learning.domain.gamification.service.QuestRules;
import com.ieltspath.learning.domain.mastery.aggregate.MasteryProfile;
import com.ieltspath.learning.domain.mastery.repository.MasteryProfileRepository;
import com.ieltspath.learning.domain.mastery.vo.MasteryTier;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.ieltspath.learning.application.mastery.service.QuestionEventsAppended;
import com.ieltspath.learning.application.study.service.LearnerTimezones;

/**
 * A learner's three daily quests: made on first use of the day, advanced by the answers a submission writes, and paid
 * once when completed. Callers hold the learner lock; progress and reward commit with the answers that earned them, except
 * on the first use of a day, when the quests are made just after that commit so that Content is not called inside it.
 * Quests are only made inside a learner's own request: choosing the weakness target
 * reads Content with that request's bearer token, which a message consumer does not have, so a result applied by the
 * consumer never reaches this service (see {@link QuestionEventsAppended#submittedAnswers()}).
 */
@Component
public class QuestService {
    private static final Logger log = LoggerFactory.getLogger(QuestService.class);

    private final QuestRepository quests;
    private final MasteryProfileRepository profiles;
    private final ReviewItemRepository reviews;
    private final TopicCatalog topicCatalog;
    private final GamificationRecorder gamification;
    private final LearnerTimezones timezones;
    private final BadgeService badges;
    private final Params params;
    private final Clock clock = Clock.systemUTC();

    public QuestService(QuestRepository quests, MasteryProfileRepository profiles, ReviewItemRepository reviews,
                        TopicCatalog topicCatalog, GamificationRecorder gamification,
                        LearnerTimezones timezones, BadgeService badges,
                        @Value("${learning.gamification.quests.practice-required:5}") int practiceRequired,
                        @Value("${learning.gamification.quests.practice-xp:20}") int practiceXp,
                        @Value("${learning.gamification.quests.weakness-required:3}") int weaknessRequired,
                        @Value("${learning.gamification.quests.weakness-xp:30}") int weaknessXp,
                        @Value("${learning.gamification.quests.plus-required:10}") int plusRequired,
                        @Value("${learning.gamification.quests.plus-xp:30}") int plusXp,
                        @Value("${learning.gamification.quests.streak-xp:10}") int streakXp) {
        this.quests = quests;
        this.profiles = profiles;
        this.reviews = reviews;
        this.topicCatalog = topicCatalog;
        this.gamification = gamification;
        this.timezones = timezones;
        this.badges = badges;
        this.params = new Params(practiceRequired, practiceXp, weaknessRequired, weaknessXp,
                plusRequired, plusXp, streakXp);
    }

    /** The learner's local date now. */
    public LocalDate today(UUID userId) {
        return LocalDate.now(clock.withZone(timezones.zoneOf(userId)));
    }

    /** Whether the quests of the day are already made. */
    public boolean made(UUID userId, LocalDate day) {
        return !quests.find(userId, day).isEmpty();
    }

    /**
     * The knowledge points that have a practice set, which choosing the weakness target needs; empty when the content
     * service cannot answer. Content is called, so this is asked with no transaction open.
     */
    public Optional<Set<UUID>> practicablePoints() {
        try {
            Set<UUID> withPractice = new HashSet<>();
            for (LearningContentClient.Topic topic : topicCatalog.topics(false)) {
                for (LearningContentClient.KnowledgePoint point : topic.knowledgePoints()) {
                    if (point.hasPracticeSet()) withPractice.add(point.id());
                }
            }
            return Optional.of(withPractice);
        } catch (RuntimeException failure) {
            log.warn("Quest target unavailable, using the longer practice quest: errorType={}",
                    failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** Today's quests, made now if the day has none yet; {@code practicable} is {@link #practicablePoints()}. */
    public List<Quest> ensureToday(UUID userId, LocalDate today, Optional<Set<UUID>> practicable) {
        List<Quest> found = quests.find(userId, today);
        if (!found.isEmpty()) return found;
        Optional<UUID> target = practicable.flatMap(points -> weaknessTarget(userId, points));
        List<NewQuest> made = new ArrayList<>();
        for (Spec spec : QuestRules.dailySet(params, target.isPresent())) {
            made.add(new NewQuest(spec.type().name(), spec.type() == Type.WEAKNESS ? target.orElseThrow() : null,
                    spec.required(), spec.xp(), 0));
        }
        quests.insertIfAbsent(userId, today, made);
        return quests.find(userId, today);
    }

    /**
     * Advances the quests of the day the learner answered with the new answers of a submission, and pays those it
     * completes. {@code events} are answers submitted in Learning, never assessment results.
     */
    public void record(UUID userId, List<QuestionAttemptEvent> events, Optional<Set<UUID>> practicable) {
        if (events.isEmpty()) return;
        LocalDate today = dayOf(userId, events);
        List<Quest> todays = ensureToday(userId, today, practicable);
        UUID target = todays.stream().filter(quest -> quest.type().equals(Type.WEAKNESS.name())).findFirst()
                .map(Quest::targetKnowledgePointId).orElse(null);
        int practice = 0;
        int weakness = 0;
        for (QuestionAttemptEvent event : events) {
            if (QuestRules.isPracticeAnswer(event.source(), event.correct(), event.firstSubmission())) practice++;
            if (QuestRules.isWeaknessAnswer(event.source(), event.correct(), event.firstSubmission(),
                    event.knowledgePointIds(), target)) {
                weakness++;
            }
        }
        Instant now = clock.instant();
        // Any answer is activity today, which is all the streak quest asks for.
        for (Quest quest : todays) {
            int amount = switch (Type.valueOf(quest.type())) {
                case PRACTICE, PRACTICE_PLUS -> practice;
                case WEAKNESS -> weakness;
                case STREAK -> 1;
            };
            quests.addProgress(userId, today, quest.type(), amount, now).ifPresent(done -> pay(userId, done));
        }
    }

    /**
     * {@link #record} when the quests of the answers' day exist; false, with nothing written, when they have to be made
     * first, which needs {@link #practicablePoints()}.
     */
    public boolean recordIfMade(UUID userId, List<QuestionAttemptEvent> events) {
        if (events.isEmpty()) return true;
        if (!made(userId, dayOf(userId, events))) return false;
        record(userId, events, Optional.empty());
        return true;
    }

    private LocalDate dayOf(UUID userId, List<QuestionAttemptEvent> events) {
        Instant answeredAt = events.stream().map(QuestionAttemptEvent::answeredAt).max(Instant::compareTo)
                .orElseThrow(() -> new IllegalArgumentException("Quest progress needs submitted answers"));
        return LocalDate.ofInstant(answeredAt, timezones.zoneOf(userId));
    }

    private void pay(UUID userId, Quest quest) {
        gamification.recordQuestReward(userId, quest.id().toString(), quest.xpReward());
        badges.onQuestCompleted(userId);
    }

    /**
     * The point to work on: a point still being built that has a practice set or a blocking review. If it cannot be
     * chosen, the learner gets the longer practice quest instead of an error.
     */
    private Optional<UUID> weaknessTarget(UUID userId, Set<UUID> withPractice) {
        try {
            Set<UUID> blocking = new HashSet<>();
            for (PendingReview review : reviews.findPending(userId)) {
                if (review.blocking()) blocking.add(review.knowledgePointId());
            }
            List<Candidate> candidates = new ArrayList<>();
            for (MasteryProfile profile : profiles.findAll(userId)) {
                if (profile.tier() != MasteryTier.PRIORITY && profile.tier() != MasteryTier.CONSOLIDATE) continue;
                UUID point = profile.knowledgePointId();
                candidates.add(new Candidate(point, profile.mastery(), blocking.contains(point),
                        blocking.contains(point) || withPractice.contains(point)));
            }
            return QuestRules.pickWeakness(candidates);
        } catch (RuntimeException failure) {
            log.warn("Quest target unavailable, using the longer practice quest: userId={}, errorType={}", userId,
                    failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
