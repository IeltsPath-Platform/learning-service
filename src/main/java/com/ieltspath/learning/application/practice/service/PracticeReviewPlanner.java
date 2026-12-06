package com.ieltspath.learning.application.practice.service;

import com.ieltspath.learning.application.mastery.service.FirstAttemptMistakes;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Lesson;
import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.shared.service.RemoteReads;
import com.ieltspath.learning.domain.mastery.repository.KnowledgeEvidenceRepository;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.service.PracticeReviewRule;
import com.ieltspath.learning.domain.review.service.ReviewRule;
import com.ieltspath.learning.domain.review.vo.PendingReview;
import com.ieltspath.learning.domain.review.vo.PracticeReviewCandidate;
import com.ieltspath.learning.domain.review.vo.PromotedReview;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The reviews a failed practice set leads to: the knowledge points that fell short and have unseen practice sets left,
 * a weak point whose suggestion is still pending turning into a blocking review, and the new suggestions.
 */
@Component
public class PracticeReviewPlanner {
    private static final int MIN_SET_QUESTIONS = 3;
    private static final Set<String> SUGGESTION_TRIGGERS = Set.of("PRACTICE", "ERROR_PATTERN");

    private final ReviewItemRepository reviews;
    private final FirstAttemptMistakes mistakes;
    private final KnowledgeEvidenceRepository evidence;
    private final PracticeContent content;
    private final PracticeReviewRule reviewRule = new PracticeReviewRule();

    public PracticeReviewPlanner(ReviewItemRepository reviews, FirstAttemptMistakes mistakes,
                                 KnowledgeEvidenceRepository evidence, PracticeContent content) {
        this.reviews = reviews;
        this.mistakes = mistakes;
        this.evidence = evidence;
        this.content = content;
    }

    /** The new suggestions to store and the suggestions that became blocking. */
    public record Plan(List<PracticeReviewCandidate> candidates, List<PromotedReview> promoted) {
        public static Plan none() {
            return new Plan(List.of(), List.of());
        }
    }

    /**
     * Plans the reviews of a counted submission that did not pass. The pending suggestions that became blocking are
     * promoted here; storing the new candidates is left to the caller.
     */
    public Plan plan(UUID userId, PracticeAttempt attempt, Lesson lesson, ItemGrading.Graded graded,
                     List<PracticeReviewRule.ItemOutcome> outcomes,
                     Map<LearningSkill, List<PracticeReviewRule.ItemOutcome>> outcomesBySkill,
                     Set<UUID> revealed, RemoteReads reads) {
        Set<UUID> kps = new HashSet<>();
        for (var item : outcomes) kps.addAll(item.knowledgePointIds());
        Set<UUID> excluded = new HashSet<>(revealed);
        excluded.add(attempt.packageId());
        List<UUID> availabilityPoints = kps.stream().sorted(Comparator.comparing(UUID::toString)).toList();
        List<UUID> availabilityExcluded = excluded.stream().sorted(Comparator.comparing(UUID::toString)).toList();
        Map<UUID, Integer> availability = kps.isEmpty() ? Map.of()
                : reads.get(RemoteReads.key("practiceSetAvailability", availabilityPoints, availabilityExcluded),
                        () -> unseenSets(availabilityPoints, availabilityExcluded));
        Set<UUID> blockingKps = new HashSet<>();
        Set<UUID> suggestionKps = new HashSet<>();
        Set<UUID> otherOptionalKps = new HashSet<>();
        for (PendingReview review : reviews.findPending(userId)) {
            if (review.blocking()) blockingKps.add(review.knowledgePointId());
            else if (SUGGESTION_TRIGGERS.contains(review.triggerKind())) suggestionKps.add(review.knowledgePointId());
            else otherOptionalKps.add(review.knowledgePointId());
        }
        var needs = reviewNeeds(graded, outcomes, outcomesBySkill, blockingKps, availability);
        // Weak again while the system's suggestion is still pending: that review now blocks.
        Set<UUID> repeatKps = needs.stream().map(PracticeReviewRule.Need::knowledgePointId)
                .filter(suggestionKps::contains).collect(Collectors.toSet());
        List<PromotedReview> promoted = reviews.promoteSuggestionsToBlocking(userId, repeatKps);
        // First weakness: a suggestion. A point holding a review the learner picked gets no second review.
        var fresh = needs.stream().filter(need -> !suggestionKps.contains(need.knowledgePointId())
                && !otherOptionalKps.contains(need.knowledgePointId())).toList();
        Set<UUID> wrongInLesson = fresh.isEmpty() ? Set.of() : mistakes.of(userId, lesson);
        Map<UUID, LearningSkill> kpSkills = new HashMap<>();
        if (!fresh.isEmpty()) evidence.findMasteryHistories(userId).stream().filter(history -> history.skill() != null)
                .forEach(history -> kpSkills.put(history.knowledgePointId(), history.skill()));
        List<PracticeReviewCandidate> candidates = fresh.stream().map(need -> {
            var start = ReviewRule.initialStage(need.kpPercent(), wrongInLesson.contains(need.knowledgePointId()));
            return new PracticeReviewCandidate(UUID.randomUUID(), attempt.lessonId(), need.knowledgePointId(),
                    kpSkills.getOrDefault(need.knowledgePointId(), attempt.skill()), attempt.id(), need.kpPercent(),
                    start.stage(), start.theoryReason(), false);
        }).toList();
        return new Plan(candidates, promoted);
    }

    private Map<UUID, Integer> unseenSets(List<UUID> points, List<UUID> excluded) {
        var counts = content.practiceSetAvailability(points, excluded, MIN_SET_QUESTIONS);
        return counts == null ? Map.of() : counts;
    }

    /**
     * Each objective skill below the pass mark is judged on its own items, so a weak Listening part of a mixed set
     * does not send its Reading knowledge points to review. Writing criteria use optional reviews separately. A set whose sections name
     * no skill is judged as a whole.
     */
    private List<PracticeReviewRule.Need> reviewNeeds(ItemGrading.Graded graded,
                                                      List<PracticeReviewRule.ItemOutcome> outcomes,
                                                      Map<LearningSkill, List<PracticeReviewRule.ItemOutcome>> bySkill,
                                                      Set<UUID> pending, Map<UUID, Integer> availability) {
        if (graded.skillScores().isEmpty()) {
            return reviewRule.derive(graded.percent(), true, outcomes, pending, availability);
        }
        List<PracticeReviewRule.Need> needs = new ArrayList<>();
        Set<UUID> claimed = new HashSet<>(pending);
        for (var score : graded.skillScores()) {
            if (score.passed() || score.skill() == LearningSkill.WRITING) continue;
            // A skill whose only items were recorded answers has no objective item to review.
            if (!bySkill.containsKey(score.skill())) continue;
            var skillNeeds = reviewRule.derive(score.percent(), true, bySkill.get(score.skill()), claimed,
                    availability);
            skillNeeds.forEach(need -> claimed.add(need.knowledgePointId()));
            needs.addAll(skillNeeds);
        }
        return needs;
    }
}
