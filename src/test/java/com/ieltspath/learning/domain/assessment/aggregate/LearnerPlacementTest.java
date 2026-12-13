package com.ieltspath.learning.domain.assessment.aggregate;

import com.ieltspath.learning.domain.shared.vo.BandLevel;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class LearnerPlacementTest {
    private static final Instant COMPLETED = Instant.parse("2026-10-06T10:00:00Z");

    @Test
    void newerPlacementReplacesTheEstimateButOlderOrEqualDifferentAttemptsDoNot() {
        UUID first = UUID.randomUUID();
        LearnerPlacement placement = LearnerPlacement.create(UUID.randomUUID(), band("5.5"), first, null, COMPLETED);
        UUID newer = UUID.randomUUID();
        assertThat(placement.record(band("6.0"), newer, null, COMPLETED.plusSeconds(1))).isTrue();
        assertThat(placement.record(band("4.0"), first, null, COMPLETED)).isFalse();
        assertThat(placement.record(band("7.0"), UUID.randomUUID(), null, COMPLETED.plusSeconds(1))).isFalse();
        assertThat(placement.band()).isEqualTo(band("6.0"));
        assertThat(placement.attemptId()).isEqualTo(newer);
        assertThat(placement.completedAt()).isEqualTo(COMPLETED.plusSeconds(1));
    }

    @Test
    void regradeOfTheCurrentAttemptReplacesTheEstimateRegardlessOfCompletionTime() {
        UUID attempt = UUID.randomUUID();
        LearnerPlacement placement = LearnerPlacement.create(UUID.randomUUID(), band("5.5"), attempt, null, COMPLETED);
        assertThat(placement.record(band("6.5"), attempt, null, COMPLETED)).isTrue();
        assertThat(placement.band()).isEqualTo(band("6.5"));
        assertThat(placement.record(band("6.0"), attempt, null, COMPLETED.minusSeconds(1))).isTrue();
        assertThat(placement.band()).isEqualTo(band("6.0"));
    }

    @Test
    void invalidReplacementDoesNotPartiallyChangeThePlacement() {
        UUID attempt = UUID.randomUUID();
        LearnerPlacement placement = LearnerPlacement.create(UUID.randomUUID(), band("5.5"), attempt, null, COMPLETED);
        assertThatThrownBy(() -> placement.record(band("6.0"), null, null, COMPLETED.plusSeconds(1)))
                .isInstanceOf(NullPointerException.class);
        assertThat(placement.band()).isEqualTo(band("5.5"));
        assertThat(placement.attemptId()).isEqualTo(attempt);
    }

    private static BandLevel band(String value) { return new BandLevel(new BigDecimal(value)); }

    @Test
    void attemptsAreOrderedByWhenTheyWereHandedInNotWhenTheyWereGraded() {
        LearnerPlacement placement = LearnerPlacement.create(UUID.randomUUID(), band("6.5"), UUID.randomUUID(),
                COMPLETED, COMPLETED.plusSeconds(10));

        assertThat(placement.record(band("4.0"), UUID.randomUUID(), COMPLETED.minusSeconds(60),
                COMPLETED.plusSeconds(3600))).isFalse();
        UUID newer = UUID.randomUUID();
        assertThat(placement.record(band("5.0"), newer, COMPLETED.plusSeconds(1), COMPLETED.plusSeconds(5))).isTrue();
        assertThat(placement.submittedAt()).isEqualTo(COMPLETED.plusSeconds(1));
        assertThat(placement.attemptId()).isEqualTo(newer);
    }
}
