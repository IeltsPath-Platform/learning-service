package com.ieltspath.learning.domain.gamification.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BadgeRulesTest {
    @Test
    void aStreakEarnsEveryBadgeUpToItsLength() {
        assertThat(BadgeRules.reached(BadgeRules.STREAK, 2)).isEmpty();
        assertThat(BadgeRules.reached(BadgeRules.STREAK, 3)).containsExactly("STREAK_3");
        assertThat(BadgeRules.reached(BadgeRules.STREAK, 7)).containsExactly("STREAK_3", "STREAK_7");
        assertThat(BadgeRules.reached(BadgeRules.STREAK, 30))
                .containsExactly("STREAK_3", "STREAK_7", "STREAK_14", "STREAK_30");
        assertThat(BadgeRules.reached(BadgeRules.STREAK, 365)).hasSize(8).endsWith("STREAK_365");
    }

    @Test
    void maintainedPointsEarnTheirBadgesFromFiveToTwoHundred() {
        assertThat(BadgeRules.reached(BadgeRules.MAINTAINED, 4)).isEmpty();
        assertThat(BadgeRules.reached(BadgeRules.MAINTAINED, 10)).containsExactly("KP_MAINTAIN_5", "KP_MAINTAIN_10");
        assertThat(BadgeRules.reached(BadgeRules.MAINTAINED, 200)).hasSize(6).endsWith("KP_MAINTAIN_200");
    }

    @Test
    void levelsAndQuestsEarnTheirBadgesAtEachMilestone() {
        assertThat(BadgeRules.reached(BadgeRules.LEVEL, 4)).isEmpty();
        assertThat(BadgeRules.reached(BadgeRules.LEVEL, 10)).containsExactly("LEVEL_5", "LEVEL_10");
        assertThat(BadgeRules.reached(BadgeRules.LEVEL, 50)).hasSize(5).endsWith("LEVEL_50");
        assertThat(BadgeRules.reached(BadgeRules.QUESTS, 9)).isEmpty();
        assertThat(BadgeRules.reached(BadgeRules.QUESTS, 30)).containsExactly("QUESTS_10", "QUESTS_30");
        assertThat(BadgeRules.reached(BadgeRules.QUESTS, 300)).hasSize(4).endsWith("QUESTS_300");
    }

    @Test
    void onlyCountableBadgesHaveATarget() {
        assertThat(BadgeRules.target("STREAK_30")).isEqualTo(30);
        assertThat(BadgeRules.target("STREAK_365")).isEqualTo(365);
        assertThat(BadgeRules.target("LEVEL_10")).isEqualTo(10);
        assertThat(BadgeRules.target(BadgeRules.COURSE_PASSED)).isNull();
        assertThat(BadgeRules.target(BadgeRules.FIRST_TOPIC_TEST)).isNull();
    }
}
