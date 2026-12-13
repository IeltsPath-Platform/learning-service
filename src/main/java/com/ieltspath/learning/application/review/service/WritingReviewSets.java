package com.ieltspath.learning.application.review.service;

import com.ieltspath.learning.application.curriculum.result.LessonResult;
import com.ieltspath.learning.application.practice.result.PracticeAttemptView;
import com.ieltspath.learning.application.practice.service.ItemGrading;
import com.ieltspath.learning.application.practice.service.PracticeAttemptViewAssembler;
import com.ieltspath.learning.application.review.result.ReviewResult;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.shared.port.LearningContentClient.Item;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PackageVersion;
import com.ieltspath.learning.application.shared.port.LearningContentClient.PracticeSet;
import com.ieltspath.learning.application.shared.port.PracticeContent;
import com.ieltspath.learning.application.writing.service.EssayPrompts;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.aggregate.ReviewItem;
import com.ieltspath.learning.domain.review.entity.ReviewSet;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.shared.vo.LearningSkill;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import com.ieltspath.learning.domain.writing.repository.WritingSubmissionRepository;
import com.ieltspath.learning.domain.writing.service.WritingFailureQuote;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The prompts of a Writing review: finds a short writing prompt the learner has not seen, opens the practice attempt the
 * learner writes it in, and finds the sentence of the learner's own graded essay that the reminder quotes. Content is read
 * by {@link #nextPrompt}, which must run with no transaction and no learner lock held; everything else reads or writes the
 * local database only.
 */
@Component
public class WritingReviewSets {
    /** Sets fetched from Content before one with the right shape is chosen; 10 is Content's maximum. */
    private static final int CANDIDATES = 10;

    private final PracticeContent content;
    private final ReviewItemRepository reviews;
    private final PracticeAttemptRepository attempts;
    private final WritingSubmissionRepository essays;
    private final PracticeAttemptViewAssembler view;
    private final WritingFailureQuote quotes = new WritingFailureQuote();
    private final Clock clock = Clock.systemUTC();

    public WritingReviewSets(PracticeContent content, ReviewItemRepository reviews, PracticeAttemptRepository attempts,
                             WritingSubmissionRepository essays, PracticeAttemptViewAssembler view) {
        this.content = content;
        this.reviews = reviews;
        this.attempts = attempts;
        this.essays = essays;
        this.view = view;
    }

    /** A prompt to give: the set Content found and its package version, whose shape was checked. */
    public record Prompt(PracticeSet set, PackageVersion version) {}

    /**
     * The first unseen prompt of the point that is exactly one short writing question, with its package version. A set that
     * needs a plan feature, or whose version is gone or has another shape, is passed over. Empty when none is left.
     */
    public Optional<Prompt> nextPrompt(UUID userId, UUID knowledgePointId) {
        Set<UUID> excluded = new HashSet<>(attempts.revealedPackageIds(userId));
        excluded.addAll(reviews.assignedPackageIds(userId));
        List<UUID> excludedList = excluded.stream().sorted(Comparator.comparing(UUID::toString)).toList();
        List<PracticeSet> candidates = content.searchShortWritingSets(knowledgePointId, excludedList, CANDIDATES);
        for (PracticeSet candidate : candidates == null ? List.<PracticeSet>of() : candidates) {
            if (candidate.requiredFeatureKey() != null || excluded.contains(candidate.packageId())) continue;
            PackageVersion version;
            try {
                version = content.getPackageVersion(candidate.packageVersionId());
            } catch (LearningRequestException error) {
                if (error.getStatus() != 404 || !"NOT_FOUND".equals(error.getCode())) throw error;
                continue;
            }
            if (isShortPrompt(version)) return Optional.of(new Prompt(candidate, version));
        }
        return Optional.empty();
    }

    /** The package version of a review set already given, for showing it again; empty when Content no longer has it. */
    public Optional<PackageVersion> versionOf(ReviewSet set) {
        try {
            PackageVersion version = content.getPackageVersion(set.packageVersionId());
            return isShortPrompt(version) ? Optional.of(version) : Optional.empty();
        } catch (LearningRequestException error) {
            if (error.getStatus() != 404 || !"NOT_FOUND".equals(error.getCode())) throw error;
            return Optional.empty();
        }
    }

    /** True for a package of exactly one question that is a short writing prompt with a question id. */
    static boolean isShortPrompt(PackageVersion version) {
        if (version == null || version.sections() == null) return false;
        List<Item> items = ItemGrading.orderedItems(version);
        if (items.size() != 1 || !ItemGrading.isEssay(items.getFirst())) return false;
        var prompt = EssayPrompts.of(items.getFirst());
        return prompt.shortPrompt() && prompt.questionId() != null;
    }

    /**
     * The open attempt the learner writes the review's open set in, started now when there is none. It is a free attempt on
     * the review's point; it is never submitted as a set, the review decides from the first graded essay instead. Run under
     * the learner lock.
     */
    public PracticeAttempt attemptFor(UUID userId, ReviewItem review, ReviewSet set) {
        Optional<PracticeAttempt> open = attempts.findOpen(userId, set.packageId(),
                com.ieltspath.learning.domain.practice.vo.PracticeOrigin.FREE);
        if (open.isPresent()) return open.get();
        PracticeAttempt attempt = PracticeAttempt.startFree(UUID.randomUUID(), userId, review.knowledgePointId(),
                Set.of(LearningSkill.WRITING), set.packageId(), set.packageVersionId(), clock.instant());
        attempts.insert(attempt);
        return attempt;
    }

    public PracticeAttemptView viewOf(PracticeAttempt attempt, PackageVersion version) {
        return view.assemble(attempt, version);
    }

    /**
     * The sentence the reminder shows: from the essay that failed the review's newest answered prompt, or else from the
     * essay whose grade raised the review. Empty when that grade quoted nothing for the point (a band, an essay still with an
     * examiner, no essay recorded).
     */
    public Optional<ReviewResult.FailedSentence> failedSentence(UUID userId, ReviewItem review) {
        Optional<WritingSubmission> essay = failedSubmission(userId, review);
        if (essay.isEmpty() || essay.get().grade() == null) return Optional.empty();
        List<UUID> points = new ArrayList<>(List.of(review.knowledgePointId()));
        return quotes.find(essay.get().grade(), points)
                .map(quote -> new ReviewResult.FailedSentence(quote.excerpt(), quote.reason(), quote.fix()));
    }

    /** The same essay as a whole, when it was a short answer judged by a checklist; empty for any other grade. */
    public Optional<ReviewResult.FailedEssay> failedEssay(UUID userId, ReviewItem review) {
        return failedSubmission(userId, review)
                .filter(essay -> essay.grade() != null && !essay.grade().checklist().isEmpty())
                .map(essay -> new ReviewResult.FailedEssay(essay.id(), essay.prompt().stem(),
                        essay.prompt().checklist().stream()
                                .map(item -> new LessonResult.ChecklistCriterion(item.code(), item.criterion())).toList()));
    }

    private Optional<WritingSubmission> failedSubmission(UUID userId, ReviewItem review) {
        Optional<WritingSubmission> essay = essays.latestFailedForReview(userId, review.id());
        if (essay.isPresent()) return essay;
        return reviews.sourceSubmissionOf(userId, review.id()).flatMap(id -> essays.findOwned(id, userId));
    }
}
