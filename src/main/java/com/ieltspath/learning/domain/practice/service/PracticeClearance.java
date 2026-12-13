package com.ieltspath.learning.domain.practice.service;

import com.ieltspath.learning.domain.practice.vo.PracticePassReason;
import com.ieltspath.learning.domain.practice.vo.PracticeStatus;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Whether a learner has cleared a lesson's Practice. When the published sets name their skills, each objective skill
 * (Reading, Listening) is cleared on its own and the Practice passes once every one of them is; Writing sets are
 * optional. Sets without skills (older Content) are judged together as before.
 *
 * <p>A practice set counts at the pass mark (70%): a skill is cleared by a submission that reached it, the first one or
 * a later retry ({@code FIRST_SUBMISSION}), or through reviews. Cleared through reviews needs at least one review of
 * it and none still PENDING: a finished review next to an open one does not clear the Practice. A DONE and a SKIPPED
 * review (no package left) both count as finished. A submission below the pass mark never clears the Practice, even
 * when every set has been tried: the learner retries a set or finishes the review it raised.
 */
public final class PracticeClearance {
    private static final Set<LearningSkill> OPTIONAL = EnumSet.of(LearningSkill.WRITING);
    private static final List<PracticePassReason> STRENGTH = List.of(PracticePassReason.FIRST_SUBMISSION,
            PracticePassReason.REVIEW_FINISHED);

    public Clearance derive(boolean lessonCompleted, Set<UUID> publishedPackages, List<AttemptFact> attempts,
                            Set<UUID> revealedPackages, List<ReviewFact> reviews, PracticePassReason stored) {
        return derive(lessonCompleted, publishedPackages.stream()
                        .collect(Collectors.toMap(id -> id, id -> Set.<LearningSkill>of())), attempts,
                revealedPackages, reviews, stored);
    }

    /** {@code publishedSets} maps each published set of the lesson to the skills of its questions. */
    public Clearance derive(boolean lessonCompleted, Map<UUID, Set<LearningSkill>> publishedSets,
                            List<AttemptFact> attempts, Set<UUID> revealedPackages, List<ReviewFact> reviews,
                            PracticePassReason stored) {
        if (stored != null) return new Clearance(PracticeStatus.PASSED, stored);
        if (!lessonCompleted) return new Clearance(PracticeStatus.LOCKED, null);
        if (publishedSets.values().stream().allMatch(Set::isEmpty)) {
            return wholeLesson(publishedSets.keySet(), attempts, reviews);
        }
        Map<LearningSkill, Set<UUID>> setsBySkill = new HashMap<>();
        publishedSets.forEach((packageId, skills) -> skills.stream().filter(skill -> !OPTIONAL.contains(skill))
                .forEach(skill -> setsBySkill.computeIfAbsent(skill, ignored -> new HashSet<>())
                        .add(packageId)));
        if (setsBySkill.isEmpty()) return new Clearance(PracticeStatus.PASSED, PracticePassReason.NO_PRACTICE);
        PracticePassReason weakest = null;
        for (var entry : setsBySkill.entrySet()) {
            PracticePassReason reason = skillReason(entry.getKey(), entry.getValue(), attempts, reviews);
            if (reason == null) return new Clearance(PracticeStatus.REQUIRED, null);
            if (weakest == null || STRENGTH.indexOf(reason) > STRENGTH.indexOf(weakest)) weakest = reason;
        }
        return new Clearance(PracticeStatus.PASSED, weakest);
    }

    /** The reason one skill is cleared, or null when it is not yet. */
    private static PracticePassReason skillReason(LearningSkill skill, Set<UUID> sets, List<AttemptFact> attempts,
                                                  List<ReviewFact> reviews) {
        if (attempts.stream().anyMatch(attempt -> sets.contains(attempt.packageId())
                && attempt.passedSkills().contains(skill))) {
            return PracticePassReason.FIRST_SUBMISSION;
        }
        List<ReviewFact> ofSkill = reviews.stream()
                .filter(review -> review.skill() == null || review.skill() == skill).toList();
        return reviewsFinished(ofSkill) ? PracticePassReason.REVIEW_FINISHED : null;
    }

    private static Clearance wholeLesson(Set<UUID> publishedPackages, List<AttemptFact> attempts,
                                         List<ReviewFact> reviews) {
        if (publishedPackages.isEmpty()) return new Clearance(PracticeStatus.PASSED, PracticePassReason.NO_PRACTICE);
        if (attempts.stream().anyMatch(attempt -> attempt.passed() && publishedPackages.contains(attempt.packageId()))) {
            return new Clearance(PracticeStatus.PASSED, PracticePassReason.FIRST_SUBMISSION);
        }
        if (reviewsFinished(reviews)) return new Clearance(PracticeStatus.PASSED, PracticePassReason.REVIEW_FINISHED);
        return new Clearance(PracticeStatus.REQUIRED, null);
    }

    /** At least one review, and none still waiting (a review left PENDING after it stopped blocking counts as done). */
    private static boolean reviewsFinished(List<ReviewFact> reviews) {
        return !reviews.isEmpty() && reviews.stream().noneMatch(review -> review.status() == ReviewStatus.PENDING
                && !review.unblocked());
    }

    /** {@code passedSkills} are the skills that reached the pass mark in that submission. */
    public record AttemptFact(UUID packageId, boolean passed, boolean countedAsEvidence, Set<LearningSkill> passedSkills) {
        public AttemptFact(UUID packageId, boolean passed, boolean countedAsEvidence) {
            this(packageId, passed, countedAsEvidence, Set.of());
        }
    }

    /** {@code skill} is the skill of the review's knowledge point; null for reviews created before skills. */
    public record ReviewFact(ReviewStatus status, LearningSkill skill, boolean blocking, boolean unblocked) {
        public ReviewFact(ReviewStatus status, LearningSkill skill, boolean blocking) {
            this(status, skill, blocking, false);
        }
        public ReviewFact(ReviewStatus status, LearningSkill skill) { this(status, skill, true, false); }
        public ReviewFact(ReviewStatus status) {
            this(status, null, true, false);
        }
    }

    public record Clearance(PracticeStatus status, PracticePassReason reason) {}
}
