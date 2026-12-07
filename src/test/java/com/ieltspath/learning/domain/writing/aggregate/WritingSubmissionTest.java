package com.ieltspath.learning.domain.writing.aggregate;

import com.ieltspath.learning.domain.writing.vo.EssayPrompt;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.ieltspath.learning.domain.writing.vo.WritingSubmissionStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WritingSubmissionTest {
    private static final Instant NOW = Instant.parse("2026-10-02T10:00:00Z");
    private static final EssayPrompt PROMPT = new EssayPrompt(UUID.randomUUID(), "Stem", "TASK_2", 250,
            new BigDecimal("6"), null, "Sample", List.of(), List.of(UUID.randomUUID()));

    private static WritingSubmission grading() {
        return WritingSubmission.start(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "essay", 260, PROMPT, 3, NOW);
    }

    private static WritingGrade band(String overall) {
        return new WritingGrade(List.of(), List.of(), "summary", new BigDecimal(overall));
    }

    @Test
    void gradedThenPaidBecomesGradedWithPassAtThePassBand() {
        WritingSubmission submission = grading();
        assertThat(submission.isNew()).isTrue();

        submission.recordGrade(band("6.0"));
        assertThat(submission.status()).isEqualTo(PAYMENT_PENDING);
        assertThat(submission.passed()).isTrue();

        submission.recordPaymentFailure("INSUFFICIENT_POINTS");
        assertThat(submission.status()).isEqualTo(PAYMENT_PENDING);
        assertThat(submission.failureCode()).isEqualTo("INSUFFICIENT_POINTS");

        UUID ledger = UUID.randomUUID();
        submission.markGraded(ledger);
        assertThat(submission.status()).isEqualTo(GRADED);
        assertThat(submission.ledgerEntryId()).isEqualTo(ledger);
        assertThat(submission.failureCode()).isNull();
    }

    private static WritingSubmission graded(int revisionNo) {
        WritingSubmission submission = grading();
        submission.recordGrade(band("6.0"));
        submission.markGraded(UUID.randomUUID());
        return revisionNo == 1 ? submission : submission.revising(UUID.randomUUID(), revisionNo);
    }

    @Test
    void aGradedLessonEssayCanBeRevisedUntilItsThirdRevision() {
        assertThat(graded(1).nextRevisionNo()).hasValue(2);
        assertThat(graded(3).nextRevisionNo()).hasValue(4);
        assertThat(graded(4).nextRevisionNo()).isEmpty();
        assertThat(graded(4).revisionLimitReached()).isTrue();
        assertThat(graded(3).revisionLimitReached()).isFalse();
    }

    @Test
    void onlyAGradedLessonEssayCanBeRevised() {
        assertThat(grading().nextRevisionNo()).isEmpty();
        WritingSubmission practice = WritingSubmission.startPractice(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "essay", 260, PROMPT, 3, NOW);
        practice.recordGrade(band("6.0"));
        practice.markGraded(UUID.randomUUID());
        assertThat(practice.nextRevisionNo()).isEmpty();
    }

    @Test
    void aRevisionRecordsItsPredecessorAndANumberInRange() {
        UUID previous = UUID.randomUUID();
        WritingSubmission revision = grading().revising(previous, 2);
        assertThat(revision.previousSubmissionId()).isEqualTo(previous);
        assertThat(revision.revisionNo()).isEqualTo(2);
        assertThat(grading().previousSubmissionId()).isNull();
        assertThat(grading().revisionNo()).isEqualTo(1);
        assertThatThrownBy(() -> grading().revising(previous, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> grading().revising(previous, 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void belowThePassBandDoesNotPass() {
        WritingSubmission submission = grading();
        submission.recordGrade(band("5.5"));
        assertThat(submission.passed()).isFalse();
    }

    private static final EssayPrompt SHORT_PROMPT = new EssayPrompt(UUID.randomUUID(), "Describe the chart.", "SHORT", 20,
            null, null, "Sample", List.of(), List.of(), UUID.randomUUID(), "PARAGRAPH", 80, List.of(
            new EssayPrompt.ChecklistItem("A", UUID.randomUUID(), "Does A"),
            new EssayPrompt.ChecklistItem("B", UUID.randomUUID(), "Does B")));

    private static WritingSubmission shortGrading() {
        return WritingSubmission.start(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "essay", 30, SHORT_PROMPT, 3, NOW);
    }

    private static WritingGrade checklist(WritingGrade.Judgment first, WritingGrade.Judgment second) {
        return new WritingGrade(List.of(), List.of(), "summary", null).withChecklist(List.of(
                new WritingGrade.ChecklistJudgment("A", null, first, null, null, null),
                new WritingGrade.ChecklistJudgment("B", null, second, null, null, null)), "Rewrite.");
    }

    @Test
    void aShortAnswerPassesWhenEveryAssessedItemPassesAndAtLeastOneWasAssessed() {
        WritingSubmission allPass = shortGrading();
        allPass.recordGrade(checklist(WritingGrade.Judgment.PASS, WritingGrade.Judgment.PASS));
        assertThat(allPass.passed()).isTrue();
        assertThat(allPass.overallBand()).isNull();

        WritingSubmission oneAssessed = shortGrading();
        oneAssessed.recordGrade(checklist(WritingGrade.Judgment.PASS, WritingGrade.Judgment.NOT_ASSESSED));
        assertThat(oneAssessed.passed()).isTrue();
    }

    @Test
    void aShortAnswerFailsOnAnyFailedItemAndWhenNothingWasAssessed() {
        WritingSubmission oneFailed = shortGrading();
        oneFailed.recordGrade(checklist(WritingGrade.Judgment.PASS, WritingGrade.Judgment.FAIL));
        assertThat(oneFailed.passed()).isFalse();

        WritingSubmission nothingAssessed = shortGrading();
        nothingAssessed.recordGrade(checklist(WritingGrade.Judgment.NOT_ASSESSED, WritingGrade.Judgment.NOT_ASSESSED));
        assertThat(nothingAssessed.passed()).isFalse();
    }

    @Test
    void aGradedShortAnswerWithoutABandStillGoesThroughPaymentToGraded() {
        WritingSubmission submission = shortGrading();
        submission.recordGrade(checklist(WritingGrade.Judgment.PASS, WritingGrade.Judgment.PASS));
        assertThat(submission.status()).isEqualTo(PAYMENT_PENDING);

        submission.markGraded(UUID.randomUUID());

        assertThat(submission.status()).isEqualTo(GRADED);
    }

    @Test
    void failedGradingCanRestartOnlyFromFailed() {
        WritingSubmission submission = grading();
        submission.fail("LLM_UNAVAILABLE");
        assertThat(submission.status()).isEqualTo(FAILED);

        Instant later = NOW.plusSeconds(30);
        submission.restart(later);
        assertThat(submission.status()).isEqualTo(GRADING);
        assertThat(submission.failureCode()).isNull();
        assertThat(submission.gradingStartedAt()).isEqualTo(later);

        assertThatThrownBy(() -> submission.restart(later)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void staleGradingIsAbandoned() {
        WritingSubmission submission = grading();
        assertThat(submission.isStale(NOW)).isFalse();
        assertThat(submission.isStale(NOW.plusSeconds(1))).isTrue();

        submission.abandon();
        assertThat(submission.status()).isEqualTo(FAILED);
        assertThat(submission.failureCode()).isEqualTo(WritingSubmission.ABANDONED);
        assertThat(submission.isStale(NOW.plusSeconds(1))).isFalse();
    }

    @Test
    void transitionsOutOfOrderAreRejected() {
        WritingSubmission submission = grading();
        assertThatThrownBy(() -> submission.markGraded(UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> submission.recordPaymentFailure("X")).isInstanceOf(IllegalStateException.class);

        submission.recordGrade(band("7.0"));
        assertThatThrownBy(() -> submission.fail("LLM_UNAVAILABLE")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> submission.recordGrade(band("7.0"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void persistedStatusFollowsSuccessfulWrites() {
        WritingSubmission submission = WritingSubmission.restore(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "essay", 260, PROMPT, 3, GRADING, null, null,
                null, null, NOW);
        submission.recordGrade(band("6.5"));
        assertThat(submission.persistedStatus()).isEqualTo(GRADING);

        submission.persisted();
        assertThat(submission.persistedStatus()).isEqualTo(PAYMENT_PENDING);
    }
}
