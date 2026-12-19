package com.ieltspath.learning.application.review.usecase;

import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.curriculum.service.CompletedLessonLocator;
import com.ieltspath.learning.application.mastery.result.ErrorTrapResult;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;
import com.ieltspath.learning.application.mastery.service.KnowledgePointDirectory;
import com.ieltspath.learning.application.review.result.ReviewBasketResult.OptionalItem;
import com.ieltspath.learning.application.review.result.ReviewBasketResult.RequiredItem;
import com.ieltspath.learning.application.review.result.ReviewBasketResult;
import com.ieltspath.learning.application.review.service.ErrorTypeTexts;
import com.ieltspath.learning.domain.mastery.aggregate.MasteryProfile;
import com.ieltspath.learning.domain.mastery.repository.MasteryProfileRepository;
import com.ieltspath.learning.domain.mastery.service.MainErrorRule;
import com.ieltspath.learning.domain.mastery.vo.MasteryTier;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The learner's review basket: what is required, what is worth consolidating, and what is due to maintain. */
@Service
public class GetReviewBasketUseCase {
    /** The smallest set Content may hand out as a review. */
    public static final int MIN_SET_QUESTIONS = 3;
    private static final int MAX_DECAYED_POINTS = 10;

    private final MasteryProfileRepository profiles;
    private final ReviewItemRepository reviews;
    private final PracticeAttemptRepository attempts;
    private final PracticeContent content;
    private final KnowledgePointDirectory directory;
    private final ErrorTrapCatalog errorTraps;
    private final ErrorTypeTexts errorTypeTexts;
    private final CompletedLessonLocator lessonLocator;
    private final int reserve;
    private final Clock clock = Clock.systemUTC();

    @Autowired
    public GetReviewBasketUseCase(MasteryProfileRepository profiles, ReviewItemRepository reviews,
                                  PracticeAttemptRepository attempts, PracticeContent content,
                                  KnowledgePointDirectory directory, ErrorTrapCatalog errorTraps,
                                  ErrorTypeTexts errorTypeTexts, CompletedLessonLocator lessonLocator,
                                  @Value("${learning.free-practice.reserve:2}") int reserve) {
        this.profiles = profiles;
        this.reviews = reviews;
        this.attempts = attempts;
        this.content = content;
        this.directory = directory;
        this.errorTraps = errorTraps;
        this.errorTypeTexts = errorTypeTexts;
        this.lessonLocator = lessonLocator;
        this.reserve = reserve;
    }

    public ReviewBasketResult execute(UUID userId) {
        Instant now = clock.instant();
        List<PendingReview> pending = reviews.findPending(userId);
        Map<UUID, UUID> optionalReviewByPoint = new HashMap<>();
        Map<UUID, PendingReview> optionalByPoint = new HashMap<>();
        List<PendingReview> blocking = new ArrayList<>();
        for (PendingReview review : pending) {
            if (review.blocking()) blocking.add(review);
            else {
                optionalReviewByPoint.put(review.knowledgePointId(), review.reviewId());
                optionalByPoint.put(review.knowledgePointId(), review);
            }
        }

        // A point with a blocking review is listed as required, not offered again as an optional one.
        Set<UUID> blockedPoints = new HashSet<>();
        blocking.forEach(review -> blockedPoints.add(review.knowledgePointId()));
        List<MasteryProfile> learnerProfiles = profiles.findAll(userId);
        List<MasteryProfile> candidates = learnerProfiles.stream()
                .filter(profile -> !blockedPoints.contains(profile.knowledgePointId()))
                .filter(profile -> profile.tier() == MasteryTier.CONSOLIDATE || isDue(profile, now)
                        || isDecayed(profile) || profile.tier() == MasteryTier.PRIORITY
                        || optionalByPoint.containsKey(profile.knowledgePointId())).toList();
        if (blocking.isEmpty() && candidates.isEmpty()) return new ReviewBasketResult(List.of(), List.of(), List.of());

        Map<UUID, KnowledgePointDirectory.Entry> described = directory.describeForDisplay();
        Map<UUID, Integer> availability = availability(userId, candidates);
        // One read of the completed lessons for every weak point that has no review yet, not one per point.
        Set<UUID> taught = lessonLocator.taughtAmong(userId, candidates.stream()
                .filter(profile -> profile.tier() == MasteryTier.PRIORITY
                        && !optionalByPoint.containsKey(profile.knowledgePointId()))
                .map(MasteryProfile::knowledgePointId).toList());
        candidates = candidates.stream()
                .filter(profile -> profile.tier() != MasteryTier.PRIORITY
                        || optionalByPoint.containsKey(profile.knowledgePointId())
                        || (availability.getOrDefault(profile.knowledgePointId(), 0) > reserve
                        && taught.contains(profile.knowledgePointId())))
                .toList();

        Map<UUID, MasteryProfile> blockedProfiles = new HashMap<>();
        learnerProfiles.stream().filter(profile -> blockedPoints.contains(profile.knowledgePointId()))
                .forEach(profile -> blockedProfiles.put(profile.knowledgePointId(), profile));
        List<RequiredItem> required = blocking.stream().map(review -> {
            var meta = described.getOrDefault(review.knowledgePointId(), KnowledgePointDirectory.Entry.UNKNOWN);
            MasteryProfile profile = blockedProfiles.get(review.knowledgePointId());
            return new RequiredItem(review.reviewId(), review.knowledgePointId(), meta.code(), meta.name(),
                    review.lessonId(), review.skill(), profile == null ? null : profile.tier().name(),
                    profile == null ? null : profile.mastery());
        }).toList();
        List<OptionalItem> consolidate = new ArrayList<>();
        List<OptionalItem> due = new ArrayList<>();
        List<OptionalItem> weak = new ArrayList<>();
        Set<UUID> decayedIncluded = new HashSet<>();
        candidates.stream().filter(GetReviewBasketUseCase::isDecayed)
                .sorted(Comparator.comparing(MasteryProfile::lastEvidenceAt,
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(profile -> profile.knowledgePointId().toString()))
                .limit(MAX_DECAYED_POINTS).forEach(profile -> decayedIncluded.add(profile.knowledgePointId()));
        Map<UUID, ErrorTrapResult> errorTrapByParent = errorTrapLabels(userId, optionalByPoint);
        for (MasteryProfile profile : candidates) {
            if (isDecayed(profile) && !decayedIncluded.contains(profile.knowledgePointId())) continue;
            var meta = described.getOrDefault(profile.knowledgePointId(), KnowledgePointDirectory.Entry.UNKNOWN);
            boolean isDecayed = isDecayed(profile);
            boolean isDue = isDecayed || isDue(profile, now);
            boolean isWeak = profile.tier() == MasteryTier.PRIORITY
                    || !isDecayed && profile.tier() != MasteryTier.CONSOLIDATE && !isDue(profile, now);
            PendingReview optional = optionalByPoint.get(profile.knowledgePointId());
            String reason = optional != null && optional.unblocked() ? "UNBLOCKED"
                    : isWeak && optional != null ? optional.triggerKind()
                    : profile.tier() == MasteryTier.PRIORITY ? "PRIORITY"
                    : isDecayed ? "DECAYED" : isDue ? "DUE" : "CONSOLIDATE";
            String skill = meta.skill() != null ? meta.skill()
                    : optional != null && optional.skill() != null ? optional.skill().name() : null;
            var item = new OptionalItem(profile.knowledgePointId(), meta.code(), meta.name(), skill,
                    profile.tier().name(), profile.mastery(), profile.nextReviewAt(), reason,
                    availability.getOrDefault(profile.knowledgePointId(), 0) > 0
                            || optionalReviewByPoint.containsKey(profile.knowledgePointId()),
                    optionalReviewByPoint.get(profile.knowledgePointId()),
                    errorTrapByParent.get(profile.knowledgePointId()));
            (isWeak ? weak : isDue ? due : consolidate).add(item);
        }
        Comparator<OptionalItem> weakestFirst = Comparator.comparingDouble(OptionalItem::mastery)
                .thenComparing(item -> item.code() == null ? "" : item.code());
        consolidate.sort(weakestFirst);
        weak.sort(weakestFirst);
        due.sort(Comparator.comparing(OptionalItem::dueAt, Comparator.nullsFirst(Comparator.naturalOrder())));
        return new ReviewBasketResult(required, List.copyOf(consolidate), List.copyOf(due), List.copyOf(weak));
    }

    public static boolean isDue(MasteryProfile profile, Instant now) {
        return profile.tier() == MasteryTier.MAINTAIN && profile.nextReviewAt() != null
                && !profile.nextReviewAt().isAfter(now);
    }

    static boolean isDecayed(MasteryProfile profile) {
        return profile.tier() == MasteryTier.INSUFFICIENT && profile.decayedFromTier() != null;
    }

    /** How many sets Content still has per point that the learner has not seen. */
    private Map<UUID, Integer> availability(UUID userId, List<MasteryProfile> candidates) {
        if (candidates.isEmpty()) return Map.of();
        Set<UUID> excluded = new HashSet<>(attempts.revealedPackageIds(userId));
        excluded.addAll(reviews.assignedPackageIds(userId));
        Map<UUID, Integer> counts = content.practiceSetAvailability(
                candidates.stream().map(MasteryProfile::knowledgePointId)
                        .sorted(Comparator.comparing(UUID::toString)).toList(),
                excluded.stream().sorted(Comparator.comparing(UUID::toString)).toList(), MIN_SET_QUESTIONS);
        return counts == null ? Map.of() : counts;
    }

    private Map<UUID, ErrorTrapResult> errorTrapLabels(UUID userId, Map<UUID, PendingReview> optionalByPoint) {
        if (errorTraps == null || errorTypeTexts == null || optionalByPoint.values().stream()
                .noneMatch(review -> "ERROR_PATTERN".equals(review.triggerKind()))) return Map.of();
        var traps = errorTraps.load();
        var childProfiles = profiles.findErrorTrapProfiles(userId);
        Map<UUID, String> codes = new HashMap<>();
        for (UUID parent : optionalByPoint.entrySet().stream()
                .filter(entry -> "ERROR_PATTERN".equals(entry.getValue().triggerKind()))
                .map(Map.Entry::getKey).toList()) {
            MainErrorRule.mainErrorCode(parent, childProfiles, traps).ifPresent(code -> codes.put(parent, code));
        }
        if (codes.isEmpty()) return Map.of();
        var texts = errorTypeTexts.byCode();
        Map<UUID, ErrorTrapResult> result = new HashMap<>();
        codes.forEach((parent, code) -> {
            ErrorTypeTexts.Text text = texts.get(code);
            if (text != null) result.put(parent, new ErrorTrapResult(code, text.name(), text.fixHint()));
        });
        return result;
    }
}
