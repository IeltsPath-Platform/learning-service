package com.ieltspath.learning.domain.mastery.service;

import com.ieltspath.learning.domain.mastery.aggregate.MasteryProfile;
import com.ieltspath.learning.domain.mastery.vo.MasteryRules;
import com.ieltspath.learning.domain.mastery.vo.MasteryTier;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MasteryPolicyTest {
    private static final Instant LAST = Instant.parse("2026-10-01T00:00:00Z");
    private final MasteryPolicy policy = new MasteryPolicy(MasteryRules.defaults());

    @Test
    void tiersCutAtTheThresholdsOnTheStoredValue() {
        assertThat(policy.tier(0.0)).isEqualTo(MasteryTier.PRIORITY);
        assertThat(policy.tier(0.599)).isEqualTo(MasteryTier.PRIORITY);
        assertThat(policy.tier(0.6)).isEqualTo(MasteryTier.CONSOLIDATE);
        assertThat(policy.tier(0.799)).isEqualTo(MasteryTier.CONSOLIDATE);
        assertThat(policy.tier(0.8)).isEqualTo(MasteryTier.MAINTAIN);
        assertThat(policy.tier(1.0)).isEqualTo(MasteryTier.MAINTAIN);
    }

    @Test
    void aScoreThatRoundsOntoAThresholdTakesTheHigherTier() {
        // 0.5996 is stored as 0.600, so the learner sees and is judged at 0.6.
        assertThat(policy.tier(0.5996)).isEqualTo(MasteryTier.CONSOLIDATE);
        assertThat(policy.tier(0.5994)).isEqualTo(MasteryTier.PRIORITY);
    }

    @Test
    void aPriorityPointHasNoDueDateBecauseABlockingReviewCoversIt() {
        assertThat(policy.nextReviewAt(MasteryTier.PRIORITY, LAST, 0)).isNull();
    }

    @Test
    void aConsolidatingPointIsDueThreeDaysAfterTheLastEvidence() {
        assertThat(policy.nextReviewAt(MasteryTier.CONSOLIDATE, LAST, 5)).isEqualTo(LAST.plusSeconds(3 * 86400L));
    }

    @Test
    void aMaintainedPointFollowsTheIntervalOfItsStreakAndStaysOnTheLastOne() {
        int[] days = {7, 14, 30, 45, 60};
        for (int streak = 0; streak < days.length; streak++) {
            assertThat(policy.nextReviewAt(MasteryTier.MAINTAIN, LAST, streak))
                    .isEqualTo(LAST.plusSeconds(days[streak] * 86400L));
        }
        assertThat(policy.nextReviewAt(MasteryTier.MAINTAIN, LAST, 99)).isEqualTo(LAST.plusSeconds(60 * 86400L));
    }

    @Test
    void aWrongAnswerResetsTheStreak() {
        assertThat(policy.nextStreak(4, MasteryTier.MAINTAIN, MasteryTier.MAINTAIN, false)).isZero();
    }

    @Test
    void aRightAnswerGrowsTheStreakWhenTheTierHolds() {
        assertThat(policy.nextStreak(2, MasteryTier.CONSOLIDATE, MasteryTier.CONSOLIDATE, true)).isEqualTo(3);
        assertThat(policy.nextStreak(2, MasteryTier.CONSOLIDATE, MasteryTier.MAINTAIN, true)).isEqualTo(3);
    }

    @Test
    void aRightAnswerThatStillDropsTheTierLeavesTheStreak() {
        assertThat(policy.nextStreak(3, MasteryTier.MAINTAIN, MasteryTier.CONSOLIDATE, true)).isEqualTo(3);
    }

    @Test
    void theFirstEvidenceStartsTheStreakAtOneWhenRight() {
        assertThat(policy.nextStreak(null, null, MasteryTier.CONSOLIDATE, true)).isEqualTo(1);
        assertThat(policy.nextStreak(null, null, MasteryTier.PRIORITY, false)).isZero();
    }

    @Test
    void aProfileUnderStricterRulesMovesTierAndDueDate() {
        MasteryProfile profile = new MasteryProfile(UUID.randomUUID(), UUID.randomUUID(), 0.7, MasteryTier.CONSOLIDATE,
                6, 2, LAST, LAST.plusSeconds(3 * 86400L), 4000L, List.of("SPELLING"));

        MasteryProfile stricter = profile.under(new MasteryPolicy(
                new MasteryRules(0.75, 0.9, List.of(5, 10), 2)));
        assertThat(stricter.tier()).isEqualTo(MasteryTier.PRIORITY);
        assertThat(stricter.nextReviewAt()).isNull();

        MasteryProfile looser = profile.under(new MasteryPolicy(new MasteryRules(0.5, 0.65, List.of(5, 10), 2)));
        assertThat(looser.tier()).isEqualTo(MasteryTier.MAINTAIN);
        assertThat(looser.nextReviewAt()).isEqualTo(LAST.plusSeconds(10 * 86400L));
        assertThat(looser.mastery()).isEqualTo(0.7);
        assertThat(looser.topErrorCodes()).containsExactly("SPELLING");
    }

    @Test
    void anInsufficientPointHasNoTierDueDateOrStreakGrowth() {
        assertThat(policy.tier(0.9, false, MasteryTier.MAINTAIN, 0.03)).isEqualTo(MasteryTier.INSUFFICIENT);
        assertThat(policy.nextReviewAt(MasteryTier.INSUFFICIENT, LAST, 3)).isNull();
        assertThat(policy.nextStreak(2, MasteryTier.MAINTAIN, MasteryTier.INSUFFICIENT, true)).isEqualTo(2);
        assertThat(policy.nextStreak(1, MasteryTier.INSUFFICIENT, MasteryTier.MAINTAIN, true)).isEqualTo(2);
    }

    @Test
    void withoutAPreviousTierTheThresholdsApplyPlainly() {
        assertThat(policy.tier(0.80, true, null, 0.03)).isEqualTo(MasteryTier.MAINTAIN);
        assertThat(policy.tier(0.80, true, MasteryTier.INSUFFICIENT, 0.03)).isEqualTo(MasteryTier.MAINTAIN);
        assertThat(policy.tier(0.59, true, MasteryTier.INSUFFICIENT, 0.03)).isEqualTo(MasteryTier.PRIORITY);
    }

    @Test
    void aTierChangesOnlyOncePastTheThresholdByTheMargin() {
        // up: from CONSOLIDATE, 0.82 is past 0.80 but not by 0.03
        assertThat(policy.tier(0.82, true, MasteryTier.CONSOLIDATE, 0.03)).isEqualTo(MasteryTier.CONSOLIDATE);
        assertThat(policy.tier(0.83, true, MasteryTier.CONSOLIDATE, 0.03)).isEqualTo(MasteryTier.MAINTAIN);
        // down: from MAINTAIN, 0.78 is under 0.80 but not by 0.03
        assertThat(policy.tier(0.78, true, MasteryTier.MAINTAIN, 0.03)).isEqualTo(MasteryTier.MAINTAIN);
        assertThat(policy.tier(0.76, true, MasteryTier.MAINTAIN, 0.03)).isEqualTo(MasteryTier.CONSOLIDATE);
        // the lower threshold works the same way
        assertThat(policy.tier(0.58, true, MasteryTier.CONSOLIDATE, 0.03)).isEqualTo(MasteryTier.CONSOLIDATE);
        assertThat(policy.tier(0.56, true, MasteryTier.CONSOLIDATE, 0.03)).isEqualTo(MasteryTier.PRIORITY);
        assertThat(policy.tier(0.62, true, MasteryTier.PRIORITY, 0.03)).isEqualTo(MasteryTier.PRIORITY);
        assertThat(policy.tier(0.63, true, MasteryTier.PRIORITY, 0.03)).isEqualTo(MasteryTier.CONSOLIDATE);
    }

    @Test
    void aScoreSwingingAroundAThresholdDoesNotFlipTheTier() {
        MasteryTier tier = MasteryTier.MAINTAIN;
        for (double score : new double[]{0.82, 0.78, 0.81, 0.79, 0.80, 0.78}) {
            tier = policy.tier(score, true, tier, 0.03);
            assertThat(tier).isEqualTo(MasteryTier.MAINTAIN);
        }
    }

    @Test
    void aBigJumpCrossesBothThresholds() {
        assertThat(policy.tier(0.90, true, MasteryTier.PRIORITY, 0.03)).isEqualTo(MasteryTier.MAINTAIN);
        assertThat(policy.tier(0.20, true, MasteryTier.MAINTAIN, 0.03)).isEqualTo(MasteryTier.PRIORITY);
    }

    @Test
    void aMaintainedPointKeepsItsTierExactlyAtTheLowerEdgeOfTheMargin() {
        assertThat(policy.tier(0.770, true, MasteryTier.MAINTAIN, 0.03)).isEqualTo(MasteryTier.MAINTAIN);
        assertThat(policy.tier(0.769, true, MasteryTier.MAINTAIN, 0.03)).isEqualTo(MasteryTier.CONSOLIDATE);
    }

    @Test
    void narrowThresholdsStillGiveAnOrderedTierForEveryScore() {
        MasteryPolicy narrow = new MasteryPolicy(new MasteryRules(0.60, 0.62, List.of(7), 3));
        for (MasteryTier previous : new MasteryTier[]{MasteryTier.PRIORITY, MasteryTier.CONSOLIDATE, MasteryTier.MAINTAIN}) {
            int lastRank = -1;
            for (int thousandths = 560; thousandths <= 660; thousandths++) {
                MasteryTier tier = narrow.tier(thousandths / 1000.0, true, previous, 0.03);
                assertThat(tier).isNotEqualTo(MasteryTier.INSUFFICIENT);
                assertThat(tier.rank()).as("from %s at %d", previous, thousandths).isGreaterThanOrEqualTo(lastRank);
                lastRank = tier.rank();
            }
        }
    }

    @Test
    void theExtremeValidRulesAreAccepted() {
        assertThat(new MasteryRules(0.01, 0.02, List.of(1), 1).maintainFrom()).isEqualTo(0.02);
        assertThat(new MasteryRules(0.6, 1.0, List.of(7), 3).maintainFrom()).isEqualTo(1.0);
    }

    @Test
    void rulesRejectNonsense() {
        assertThatThrownBy(() -> new MasteryRules(0.8, 0.6, List.of(7), 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MasteryRules(0.0, 0.8, List.of(7), 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MasteryRules(0.6, 1.1, List.of(7), 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MasteryRules(0.6, 0.8, List.of(7, 7), 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MasteryRules(0.6, 0.8, List.of(), 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MasteryRules(0.6, 0.8, List.of(7), 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
