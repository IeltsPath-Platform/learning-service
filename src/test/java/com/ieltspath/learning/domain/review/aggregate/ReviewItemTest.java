package com.ieltspath.learning.domain.review.aggregate;

import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.review.vo.TheoryReason;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewItemTest {
    private static ReviewItem pending(int failedSets) {
        return ReviewItem.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                ReviewStatus.PENDING, null, failedSets);
    }

    private static UUID assign(ReviewItem review) {
        return review.assignSet(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()).id();
    }

    @Test
    void setResultsFollowTheLadder() {
        ReviewItem passed = pending(0);
        assertThat(passed.recordSetResult(assign(passed), UUID.randomUUID(), 3, 4)).isEqualTo(ReviewStatus.DONE);
        assertThat(passed.answeredSet()).get().satisfies(set -> {
            assertThat(set.passed()).isTrue();
            assertThat(set.correct()).isEqualTo(3);
        });

        ReviewItem failed = pending(0);
        assertThat(failed.recordSetResult(assign(failed), UUID.randomUUID(), 2, 4)).isEqualTo(ReviewStatus.PENDING);
        assertThat(failed.stage()).isEqualTo(ReviewStage.THEORY);
        assertThat(failed.theoryReason()).isEqualTo(TheoryReason.SECOND_FAIL);

        ReviewItem low = pending(0);
        low.recordSetResult(assign(low), UUID.randomUUID(), 1, 4);
        assertThat(low.theoryReason()).isEqualTo(TheoryReason.LOW_SCORE);

        low.completeTheory();
        assertThat(low.stage()).isEqualTo(ReviewStage.PRACTICE);
        assertThat(low.theoryCompletedCount()).isEqualTo(1);
        assertThat(low.recordSetResult(assign(low), UUID.randomUUID(), 2, 4)).isEqualTo(ReviewStatus.PENDING);
    }

    @Test
    void aBlockingReviewReturnsToTheoryAfterItsFirstAndThirdFailuresThenUnblocksAtFour() {
        ReviewItem review = pending(0);

        assertThat(review.recordSetResult(assign(review), UUID.randomUUID(), 1, 4, 4)).isEqualTo(ReviewStatus.PENDING);
        assertThat(review.stage()).isEqualTo(ReviewStage.THEORY);
        review.completeTheory();

        assertThat(review.recordSetResult(assign(review), UUID.randomUUID(), 0, 4, 4)).isEqualTo(ReviewStatus.PENDING);
        assertThat(review.failedSets()).isEqualTo(2);
        assertThat(review.stage()).as("a second failure goes straight to a new set").isEqualTo(ReviewStage.PRACTICE);

        assertThat(review.recordSetResult(assign(review), UUID.randomUUID(), 2, 4, 4)).isEqualTo(ReviewStatus.PENDING);
        assertThat(review.failedSets()).isEqualTo(3);
        assertThat(review.stage()).isEqualTo(ReviewStage.THEORY);
        assertThat(review.theoryReason()).isEqualTo(TheoryReason.REPEATED_FAIL);
        assertThat(review.theoryCompletedCount()).isEqualTo(1);
        review.completeTheory();

        assertThat(review.recordSetResult(assign(review), UUID.randomUUID(), 0, 4, 4)).isEqualTo(ReviewStatus.PENDING);
        assertThat(review.failedSets()).isEqualTo(4);
        assertThat(review.blocking()).isFalse();
        assertThat(review.unblocked()).isTrue();
        assertThat(review.stage()).isEqualTo(ReviewStage.PRACTICE);
        assertThat(review.justUnblocked()).isTrue();
    }

    @Test
    void anUnblockedPracticeSuggestionDoesNotBecomeBlockingAgainWhenItFails() {
        ReviewItem review = optional("PRACTICE");
        review.recordSetResult(assign(review), UUID.randomUUID(), 0, 2, 4);
        review.completeTheory();
        review.recordSetResult(assign(review), UUID.randomUUID(), 0, 2, 4);
        review.recordSetResult(assign(review), UUID.randomUUID(), 0, 2, 4);
        review.completeTheory();
        review.recordSetResult(assign(review), UUID.randomUUID(), 0, 2, 4);

        assertThat(review.blocking()).isFalse();
        assertThat(review.recordSetResult(assign(review), UUID.randomUUID(), 0, 2, 4)).isEqualTo(ReviewStatus.SKIPPED);
        assertThat(review.blocking()).isFalse();
    }

    @Test
    void aReviewThatStartedAtTheoryAsksForTheoryAgainOnlyAfterItsFirstFailedSet() {
        ReviewItem review = pending(0);
        review.startWithTheory(TheoryReason.WRONG_IN_LESSON);
        review.completeTheory();

        review.recordSetResult(assign(review), UUID.randomUUID(), 3, 5);
        assertThat(review.stage()).isEqualTo(ReviewStage.THEORY);
        assertThat(review.theoryReason()).isEqualTo(TheoryReason.SECOND_FAIL);
        review.completeTheory();

        review.recordSetResult(assign(review), UUID.randomUUID(), 1, 4);
        assertThat(review.stage()).isEqualTo(ReviewStage.PRACTICE);
        assertThat(review.status()).isEqualTo(ReviewStatus.PENDING);
    }

    private static ReviewItem optional() {
        return ReviewItem.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                ReviewStatus.PENDING, null, 0, null, ReviewStage.PRACTICE, null, 0, "CONSOLIDATE", false);
    }

    private static ReviewItem optional(String trigger) {
        return ReviewItem.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                ReviewStatus.PENDING, null, 0, LearningSkill.READING, ReviewStage.PRACTICE, null, 0, trigger, false);
    }

    @Test
    void aSuggestionFromPracticeThatFailsItsSetBecomesBlockingAtTheTheoryStage() {
        ReviewItem review = optional("PRACTICE");
        var set = review.assignSet(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        assertEquals(ReviewStatus.PENDING, review.recordSetResult(set.id(), UUID.randomUUID(), 1, 2));
        assertTrue(review.blocking());
        assertEquals(ReviewStage.THEORY, review.stage());
        assertEquals(TheoryReason.SECOND_FAIL, review.theoryReason());
        assertEquals(1, review.failedSets());
    }

    @Test
    void aSuggestionThatFailsBadlyReadsTheTheoryForTheLowScore() {
        ReviewItem review = optional("PRACTICE");
        var set = review.assignSet(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        review.recordSetResult(set.id(), UUID.randomUUID(), 0, 2);
        assertEquals(TheoryReason.LOW_SCORE, review.theoryReason());
    }

    @Test
    void aPracticeSuggestionWithPriorFailuresDoesNotBecomeBlocking() {
        ReviewItem review = ReviewItem.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                ReviewStatus.PENDING, null, 1, LearningSkill.READING, ReviewStage.PRACTICE, null, 0, "PRACTICE",
                false);
        var set = review.assignSet(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

        assertEquals(ReviewStatus.SKIPPED, review.recordSetResult(set.id(), UUID.randomUUID(), 0, 2, 4));
        assertFalse(review.blocking());
    }

    @Test
    void aSuggestionThatPassesIsDoneAndStaysOptional() {
        ReviewItem review = optional("PRACTICE");
        var set = review.assignSet(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        assertEquals(ReviewStatus.DONE, review.recordSetResult(set.id(), UUID.randomUUID(), 2, 2));
        assertFalse(review.blocking());
    }

    @Test
    void aBasketReviewThatFailsIsStillSkipped() {
        ReviewItem review = optional("CONSOLIDATE");
        var set = review.assignSet(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        assertEquals(ReviewStatus.SKIPPED, review.recordSetResult(set.id(), UUID.randomUUID(), 0, 2));
        assertFalse(review.blocking());
    }

    @Test
    void anOptionalReviewIsASingleSetThatEndsDoneWhenPassed() {
        ReviewItem review = optional();
        assertThat(review.blocking()).isFalse();

        assertThat(review.recordSetResult(assign(review), UUID.randomUUID(), 3, 4)).isEqualTo(ReviewStatus.DONE);
        assertThat(review.stage()).isEqualTo(ReviewStage.PRACTICE);
    }

    @Test
    void anOptionalReviewEndsSkippedWhenItsOnlySetIsFailedAndNeverAsksForTheory() {
        ReviewItem review = optional();

        assertThat(review.recordSetResult(assign(review), UUID.randomUUID(), 1, 4)).isEqualTo(ReviewStatus.SKIPPED);
        assertThat(review.stage()).isEqualTo(ReviewStage.PRACTICE);
        assertThat(review.theoryReason()).isNull();
        assertThat(review.failedSets()).isEqualTo(1);
        assertThatThrownBy(() -> assign(review)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anOptionalReviewCannotStartWithTheory() {
        ReviewItem review = optional();
        assertThatThrownBy(() -> review.startWithTheory(TheoryReason.WRONG_IN_LESSON))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reviewsRestoredWithoutAFlagAreBlocking() {
        assertThat(pending(0).blocking()).isTrue();
    }

    @Test
    void aReviewWithNoPackageLeftCanStillBeSkippedWhilePending() {
        ReviewItem review = pending(3);
        review.skip();
        assertThat(review.status()).isEqualTo(ReviewStatus.SKIPPED);
    }

    @Test
    void stagesGuardSetsAndTheory() {
        ReviewItem practice = pending(0);
        assertThatThrownBy(practice::completeTheory).isInstanceOf(IllegalStateException.class);

        ReviewItem theory = pending(0);
        theory.startWithTheory(TheoryReason.WRONG_IN_LESSON);
        assertThat(theory.isFresh()).isFalse();
        assertThatThrownBy(() -> assign(theory)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> theory.startWithTheory(TheoryReason.WRONG_IN_LESSON))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onlyTheOpenSetOfAPendingReviewAcceptsAnswers() {
        ReviewItem review = pending(0);
        UUID setId = assign(review);

        assertThat(review.acceptsAnswersFor(UUID.randomUUID())).isFalse();
        assertThatThrownBy(() -> review.recordSetResult(UUID.randomUUID(), UUID.randomUUID(), 3, 3))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> assign(review)).isInstanceOf(IllegalStateException.class);

        review.recordSetResult(setId, UUID.randomUUID(), 3, 3);
        assertThat(review.acceptsAnswersFor(setId)).isFalse();
    }

    @Test
    void releasingABlockingReviewKeepsItPendingAsAnUnblockedOptionalReviewBackAtPractice() {
        ReviewItem review = ReviewItem.restore(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), ReviewStatus.PENDING, null, 1, LearningSkill.WRITING, ReviewStage.THEORY,
                TheoryReason.SECOND_FAIL, 0, "PRACTICE", true, false);

        review.release();

        assertThat(review.status()).isEqualTo(ReviewStatus.PENDING);
        assertThat(review.blocking()).isFalse();
        assertThat(review.unblocked()).isTrue();
        assertThat(review.justUnblocked()).isTrue();
        assertThat(review.stage()).isEqualTo(ReviewStage.PRACTICE);
        assertThat(review.theoryReason()).isNull();
    }

    @Test
    void aFinishedReviewCannotBeReleased() {
        ReviewItem review = pending(0);
        review.skip();

        assertThatThrownBy(review::release).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void finishedReviewsAreFinal() {
        ReviewItem review = pending(0);
        review.skip();
        assertThat(review.status()).isEqualTo(ReviewStatus.SKIPPED);
        assertThatThrownBy(review::skip).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> assign(review)).isInstanceOf(IllegalStateException.class);
    }
}
