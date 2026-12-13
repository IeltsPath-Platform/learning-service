package com.ieltspath.learning.application.practice.usecase;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.shared.port.CurriculumContent;
import com.ieltspath.learning.application.gamification.service.HeartsService;
import com.ieltspath.learning.application.mastery.service.KnowledgePointDirectory;
import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.practice.service.ItemGrading;
import com.ieltspath.learning.application.practice.service.PracticeAttemptViewAssembler;
import com.ieltspath.learning.application.shared.exception.AccessUnavailableException;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearnerLock;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PracticeSet;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Topic;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.service.PaywallGate;
import com.ieltspath.learning.application.shared.service.RemoteReads;
import com.ieltspath.learning.domain.curriculum.exception.LearningGateException;
import com.ieltspath.learning.domain.curriculum.repository.LearnerCurriculumRepository;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.ieltspath.learning.application.review.usecase.GetReviewBasketUseCase;

/**
 * Starts free practice on one knowledge point: a set the learner has not seen, in a course the learner is taking. The
 * last {@code learning.free-practice.reserve} unseen sets of the point stay for review, so free practice never uses
 * up what a review needs.
 */
@Service
public class StartFreePracticeUseCase {
    /** Sets fetched from Content before one within band, plan and with no essay is chosen; 10 is Content's maximum. */
    private static final int CANDIDATES = 10;

    private final LearnerLock lock;
    private final CurriculumContent curriculumContent;
    private final PracticeContent practiceContent;
    private final KnowledgePointDirectory directory;
    private final LearnerCurriculumRepository curricula;
    private final ReviewItemRepository reviews;
    private final PracticeAttemptRepository attempts;
    private final PracticeAttemptViewAssembler view;
    private final int reserve;
    private final TransactionTemplate transaction;
    private final HeartsService hearts;
    private final PaywallGate paywall;
    private final Clock clock = Clock.systemUTC();

    public StartFreePracticeUseCase(LearnerLock lock, CurriculumContent curriculumContent, PracticeContent practiceContent, KnowledgePointDirectory directory,
                                    LearnerCurriculumRepository curricula, ReviewItemRepository reviews,
                                    PracticeAttemptRepository attempts, PracticeAttemptViewAssembler view,
                                    HeartsService hearts, PaywallGate paywall,
                                    @Value("${learning.free-practice.reserve:2}") int reserve,
            PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.paywall = paywall;
        this.hearts = hearts;
        this.lock = lock;
        this.curriculumContent = curriculumContent;
        this.practiceContent = practiceContent;
        this.directory = directory;
        this.curricula = curricula;
        this.reviews = reviews;
        this.attempts = attempts;
        this.view = view;
        this.reserve = reserve;
    }

    /**
     * Plan maximum is read before the transaction. Everything else that other services answer (the topic sequence, the free
     * courses, the unseen sets, the plan, each candidate's package) is asked outside the transaction: the first time a rule
     * needs an answer it does not hold, the transaction rolls back, the call is made with nothing held, and the rules run again.
     * A rule that refuses before a call is reached never makes it, and the calls are made in the order the rules reach them.
     */
    public PracticeAttemptView execute(UUID userId, UUID knowledgePointId) {
        int heartsMax = hearts.planMax(userId); // Access answers before any transaction opens
        return RemoteReads.run(transaction, reads -> executeLocked(userId, knowledgePointId, heartsMax, reads));
    }

    private PracticeAttemptView executeLocked(UUID userId, UUID knowledgePointId, int heartsMax, RemoteReads reads) {
        lock.lock(userId);
        Topic topic = topicOf(knowledgePointId, reads);
        PaywallGate.Request paywallRequest = paywall.forLearner(userId,
                () -> reads.get(RemoteReads.key("freeCourses"), () -> curriculumContent.getFreeCourseIds()));
        paywallRequest.requireKnowledgePointOpen(topic, point(topic, knowledgePointId));
        requireOpenCourse(userId, topic);
        hearts.requireHearts(userId, heartsMax);
        List<PendingReview> blocking = reviews.findPending(userId).stream().filter(PendingReview::blocking)
                .filter(review -> review.knowledgePointId().equals(knowledgePointId)).toList();
        if (!blocking.isEmpty()) throw new LearningGateException("REVIEW_REQUIRED", blocking);

        Set<UUID> excluded = new HashSet<>(attempts.revealedPackageIds(userId));
        excluded.addAll(reviews.assignedPackageIds(userId));
        List<UUID> excludedList = excluded.stream().sorted(Comparator.comparing(UUID::toString)).toList();
        List<UUID> points = List.of(knowledgePointId);
        int unseen = reads.get(RemoteReads.key("practiceSetAvailability", points, excludedList,
                        GetReviewBasketUseCase.MIN_SET_QUESTIONS),
                () -> practiceContent.practiceSetAvailability(points, excludedList, GetReviewBasketUseCase.MIN_SET_QUESTIONS))
                .getOrDefault(knowledgePointId, 0);
        if (unseen <= reserve) throw exhausted();

        LearningSkill skill = skillOf(topic, knowledgePointId, reads).orElseThrow(() -> new LearningRequestException(409,
                "FREE_PRACTICE_UNAVAILABLE", "Điểm kiến thức này chưa có kỹ năng để luyện tập."));
        List<PracticeSet> candidates = reads.get(RemoteReads.key("searchPracticeSets", knowledgePointId, excludedList,
                        GetReviewBasketUseCase.MIN_SET_QUESTIONS, CANDIDATES),
                () -> practiceContent.searchPracticeSets(knowledgePointId, excludedList,
                        GetReviewBasketUseCase.MIN_SET_QUESTIONS, CANDIDATES));
        // One question to Access for the whole list, and only when some set needs a plan.
        boolean premium = candidates.stream().anyMatch(set -> set.requiredFeatureKey() != null)
                && reads.get(RemoteReads.key("premium"), () -> hasPlan(paywallRequest));
        BigDecimal courseBand = topic.course() == null ? null : topic.course().bandLevel();
        for (PracticeSet candidate : candidates) {
            if (!withinBand(candidate, courseBand)) continue;
            if (candidate.requiredFeatureKey() != null && !premium) continue;
            // The loop stops at the first usable candidate, so Content is asked for one package per candidate reached.
            PackageVersion version = reads.get(RemoteReads.key("packageVersion", candidate.packageVersionId()),
                    () -> practiceContent.getPackageVersion(candidate.packageVersionId()));
            if (ItemGrading.orderedItems(version).stream().anyMatch(ItemGrading::isEssay)) continue;
            Optional<PracticeAttempt> open = attempts.findOpen(userId, candidate.packageId(),
                    com.ieltspath.learning.domain.practice.vo.PracticeOrigin.FREE);
            if (open.isPresent()) return view.assemble(open.get(), version);
            PracticeAttempt attempt = PracticeAttempt.startFree(UUID.randomUUID(), userId, knowledgePointId,
                    Set.of(skill), candidate.packageId(), candidate.packageVersionId(), clock.instant());
            attempts.insert(attempt);
            return view.assemble(attempt, version);
        }
        throw exhausted();
    }

    /** A set above the band of the learner's course is too hard to offer; a set with no band has no limit. */
    private static boolean withinBand(PracticeSet set, BigDecimal courseBand) {
        return set.band() == null || courseBand == null || set.band().compareTo(courseBand) <= 0;
    }

    /**
     * Whether the learner has an active plan. A set that needs a feature is offered only to a learner with one; when Access
     * cannot answer, the learner is treated as having none.
     */
    private boolean hasPlan(PaywallGate.Request paywallRequest) {
        try {
            return paywallRequest.premiumActive();
        } catch (AccessUnavailableException unavailable) {
            return false;
        }
    }

    /** The topic that teaches the point, which Content returns only for active points. */
    private Topic topicOf(UUID knowledgePointId, RemoteReads reads) {
        return reads.get(RemoteReads.key("topicSequence"), () -> curriculumContent.getTopicSequence()).stream()
                .filter(topic -> topic.knowledgePoints().stream().anyMatch(kp -> kp.id().equals(knowledgePointId)))
                .findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy điểm kiến thức."));
    }

    /** The learner must be taking the course of the point, and the course must be open. */
    private void requireOpenCourse(UUID userId, Topic topic) {
        if (topic.course() == null) return;
        if (!topic.course().active()) {
            throw new LearningRequestException(403, "COURSE_NOT_OPEN", "Khóa học chứa điểm kiến thức này hiện đang đóng.");
        }
        boolean taking = curricula.find(userId).topics().stream()
                .anyMatch(progress -> progress.topicId().equals(topic.topicId()));
        if (!taking) {
            throw new LearningRequestException(403, "COURSE_NOT_JOINED", "Bạn chưa tham gia khóa học này.");
        }
    }

    private static com.ieltspath.learning.application.shared.port.LearningContentClient.KnowledgePoint point(
            Topic topic, UUID knowledgePointId) {
        return topic.knowledgePoints().stream().filter(item -> item.id().equals(knowledgePointId)).findFirst()
                .orElseThrow(() -> new LearningRequestException(404, "NOT_FOUND", "Không tìm thấy điểm kiến thức."));
    }

    /** The point's skill as Content names it; a point whose skill is missing or unknown cannot be practised freely. */
    private Optional<LearningSkill> skillOf(Topic topic, UUID knowledgePointId, RemoteReads reads) {
        // The directory reads the topic sequence from Content again, as it always has; it is its own call and its own answer.
        String named = reads.get(RemoteReads.key("knowledgePointDirectory"), () -> directory.describe())
                .getOrDefault(knowledgePointId, KnowledgePointDirectory.Entry.UNKNOWN).skill();
        if (named == null || named.isBlank()) return Optional.ofNullable(topic.skill());
        Optional<LearningSkill> pointSkill = Arrays.stream(LearningSkill.values())
                .filter(skill -> skill.name().equals(named.trim())).findFirst();
        return pointSkill.isPresent() ? pointSkill : Optional.ofNullable(topic.skill());
    }

    private static LearningRequestException exhausted() {
        return new LearningRequestException(409, "FREE_PRACTICE_EXHAUSTED",
                "Hiện không còn bộ bài tập luyện tập tự do nào cho điểm kiến thức này; phần còn lại được dành cho bài ôn tập.");
    }
}
