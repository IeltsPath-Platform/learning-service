package com.ieltspath.learning.application.review.service;

import com.ieltspath.learning.application.practice.service.PracticeAttemptViewAssembler;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PracticeSet;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.review.vo.ReviewStage;
import com.ieltspath.learning.domain.review.vo.ReviewStatus;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.vo.WritingGrade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WritingReviewSetsTest {
    private final LearningContentClient content = mock(LearningContentClient.class);
    private final ReviewItemRepository reviews = mock(ReviewItemRepository.class);
    private final PracticeAttemptRepository attempts = mock(PracticeAttemptRepository.class);
    private final WritingSubmissionRepository essays = mock(WritingSubmissionRepository.class);
    private final WritingReviewSets sets = new WritingReviewSets(content, reviews, attempts, essays,
            mock(PracticeAttemptViewAssembler.class));
    private final UUID user = UUID.randomUUID();
    private final UUID point = UUID.randomUUID();

    private static PracticeSet set(UUID packageId, UUID versionId, String feature) {
        return new PracticeSet(packageId, versionId, "PS-WR", 1, 1, null, feature);
    }

    private static PackageVersion version(UUID versionId, String task, int items) {
        var spec = Map.<String, Object>of("type", "ESSAY", "task", task, "minWords", 5, "maxWords", 30);
        var list = new java.util.ArrayList<Item>();
        for (int i = 0; i < items; i++) {
            list.add(new Item(UUID.randomUUID(), i + 1, "Stem", null, spec, null, null, BigDecimal.ONE, List.of(), null,
                    List.of(), UUID.randomUUID()));
        }
        return new PackageVersion(versionId, UUID.randomUUID(), "PRACTICE_SET", null, Map.of(),
                List.of(new LearningContentClient.Section(UUID.randomUUID(), "Write", "WRITING", null, 1, null, list)));
    }

    @Test
    void theFirstUnseenOneQuestionShortPromptIsChosenAndNothingSeenIsRequested() {
        UUID revealed = UUID.randomUUID(), assigned = UUID.randomUUID();
        UUID planOnly = UUID.randomUUID(), longEssay = UUID.randomUUID(), good = UUID.randomUUID(), later = UUID.randomUUID();
        UUID vPlan = UUID.randomUUID(), vLong = UUID.randomUUID(), vGood = UUID.randomUUID();
        when(attempts.revealedPackageIds(user)).thenReturn(Set.of(revealed));
        when(reviews.assignedPackageIds(user)).thenReturn(List.of(assigned));
        when(content.searchShortWritingSets(eq(point), any(), anyInt())).thenReturn(List.of(
                set(planOnly, vPlan, "PREMIUM_WRITING"), set(longEssay, vLong, null), set(good, vGood, null),
                set(later, UUID.randomUUID(), null)));
        when(content.getPackageVersion(vLong)).thenReturn(version(vLong, "TASK_2", 1));
        when(content.getPackageVersion(vGood)).thenReturn(version(vGood, "SHORT", 1));

        var prompt = sets.nextPrompt(user, point).orElseThrow();

        assertEquals(good, prompt.set().packageId());
        verify(content).searchShortWritingSets(eq(point),
                argThat(excluded -> Set.copyOf(excluded).equals(Set.of(revealed, assigned))), anyInt());
        verify(content, never()).getPackageVersion(vPlan);
    }

    @Test
    void aPackageOfSeveralQuestionsOrOfAVanishedVersionIsPassedOver() {
        UUID several = UUID.randomUUID(), gone = UUID.randomUUID();
        UUID vSeveral = UUID.randomUUID(), vGone = UUID.randomUUID();
        when(attempts.revealedPackageIds(user)).thenReturn(Set.of());
        when(reviews.assignedPackageIds(user)).thenReturn(List.of());
        when(content.searchShortWritingSets(eq(point), any(), anyInt())).thenReturn(List.of(
                set(several, vSeveral, null), set(gone, vGone, null)));
        when(content.getPackageVersion(vSeveral)).thenReturn(version(vSeveral, "SHORT", 2));
        when(content.getPackageVersion(vGone)).thenThrow(new LearningRequestException(404, "NOT_FOUND", "gone"));

        assertTrue(sets.nextPrompt(user, point).isEmpty());
    }

    @Test
    void aContentFailureOtherThanNotFoundIsNotHidden() {
        UUID broken = UUID.randomUUID(), vBroken = UUID.randomUUID();
        when(attempts.revealedPackageIds(user)).thenReturn(Set.of());
        when(reviews.assignedPackageIds(user)).thenReturn(List.of());
        when(content.searchShortWritingSets(eq(point), any(), anyInt())).thenReturn(List.of(set(broken, vBroken, null)));
        when(content.getPackageVersion(vBroken)).thenThrow(new LearningRequestException(502, "CONTENT_FAILURE", "down"));

        assertThrows(LearningRequestException.class, () -> sets.nextPrompt(user, point));
    }

    @Test
    void anOpenSetWhoseVersionIsNotAShortPromptAnyMoreCannotBeShown() {
        UUID versionId = UUID.randomUUID();
        when(content.getPackageVersion(versionId)).thenReturn(version(versionId, "TASK_2", 1));

        assertTrue(sets.versionOf(new ReviewSet(UUID.randomUUID(), UUID.randomUUID(), versionId)).isEmpty());
    }

    private ReviewItem review() {
        return ReviewItem.restore(UUID.randomUUID(), user, point, UUID.randomUUID(), ReviewStatus.PENDING, null, 0,
                LearningSkill.WRITING, ReviewStage.PRACTICE, null, 0, "WRITING_CRITERION", true);
    }

    private WritingSubmission essayWithGrade(WritingGrade grade) {
        WritingSubmission essay = mock(WritingSubmission.class);
        when(essay.grade()).thenReturn(grade);
        return essay;
    }

    private WritingGrade failedChecklist(String excerpt) {
        var item = new WritingGrade.ChecklistJudgment("AGREE", point, WritingGrade.Judgment.FAIL, excerpt, "Agreement",
                "I have a dog");
        return new WritingGrade(List.of(), List.of(), "ok", null).withChecklist(List.of(item), "rewrite");
    }

    @Test
    void theReminderQuotesTheEssayThatFailedTheNewestPromptBeforeTheEssayThatRaisedTheReview() {
        ReviewItem review = review();
        WritingSubmission failedEssay = essayWithGrade(failedChecklist("I has a dog"));
        when(essays.latestFailedForReview(user, review.id())).thenReturn(Optional.of(failedEssay));

        var sentence = sets.failedSentence(user, review).orElseThrow();

        assertEquals("I has a dog", sentence.excerpt());
        assertEquals("Agreement", sentence.reason());
        assertEquals("I have a dog", sentence.fix());
        verify(reviews, never()).sourceSubmissionOf(any(), any());
    }

    @Test
    void withNoFailedPromptTheReminderQuotesTheEssayThatRaisedTheReview() {
        ReviewItem review = review();
        UUID source = UUID.randomUUID();
        when(essays.latestFailedForReview(user, review.id())).thenReturn(Optional.empty());
        when(reviews.sourceSubmissionOf(user, review.id())).thenReturn(Optional.of(source));
        WritingSubmission sourceEssay = essayWithGrade(failedChecklist("She go home"));
        when(essays.findOwned(source, user)).thenReturn(Optional.of(sourceEssay));

        assertEquals("She go home", sets.failedSentence(user, review).orElseThrow().excerpt());
    }

    @Test
    void aGradeThatQuotesNothingOrNoEssayAtAllGivesNoSentence() {
        ReviewItem review = review();
        when(essays.latestFailedForReview(user, review.id())).thenReturn(Optional.empty());
        when(reviews.sourceSubmissionOf(user, review.id())).thenReturn(Optional.empty());
        assertTrue(sets.failedSentence(user, review).isEmpty());

        UUID source = UUID.randomUUID();
        when(reviews.sourceSubmissionOf(user, review.id())).thenReturn(Optional.of(source));
        var bandsOnly = new WritingGrade(List.of(new WritingGrade.Criterion("LR", new BigDecimal("4.5"), List.of(), List.of(),
                point)), List.of(), "ok", new BigDecimal("4.5"));
        WritingSubmission bandedEssay = essayWithGrade(bandsOnly);
        when(essays.findOwned(source, user)).thenReturn(Optional.of(bandedEssay));
        assertTrue(sets.failedSentence(user, review).isEmpty());
    }
}
