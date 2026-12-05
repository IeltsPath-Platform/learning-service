package com.ieltspath.learning.application.staff.service;

import com.ieltspath.learning.application.mastery.port.QuestionEventLog.PracticeAnswer;
import com.ieltspath.learning.application.mastery.port.QuestionEventLog;
import com.ieltspath.learning.domain.practice.aggregate.PracticeAttempt;
import com.ieltspath.learning.domain.practice.repository.PracticeAttemptRepository;
import com.ieltspath.learning.domain.review.repository.ReviewItemRepository;
import com.ieltspath.learning.domain.writing.aggregate.WritingSubmission;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import com.ieltspath.learning.application.mastery.service.ErrorTrapCatalog;

/**
 * What an accepted report does to the reviews the reported grading raised, and only those. Optional reviews of a weak
 * criterion that name the reported submission and still wait are cancelled (not done, not skipped). So are the optional
 * {@code ERROR_PATTERN} reviews the Practice attempt raised for the parent of a trap point whose evidence was taken back.
 * A Practice essay that failed its set may have made the set's Practice reviews blocking: those of the essay's own
 * knowledge points are released the way the failed-set limit releases them, and they stay in the review basket. A
 * knowledge point that another failed item of the set tests as well is left alone, since that item raised the review too.
 * An {@code ERROR_PATTERN} review made before attempts were remembered carries no link to the grading and is never touched.
 * The Practice pass, XP, streak, quests and topic progress are not changed. Runs inside the learner's lock.
 */
@Component
public class AiResultReviewEffects {
    private final ReviewItemRepository reviews;
    private final PracticeAttemptRepository attempts;
    private final QuestionEventLog events;
    private final ErrorTrapCatalog traps;

    public AiResultReviewEffects(ReviewItemRepository reviews, PracticeAttemptRepository attempts,
                                 QuestionEventLog events, ErrorTrapCatalog traps) {
        this.reviews = reviews;
        this.attempts = attempts;
        this.events = events;
        this.traps = traps;
    }

    /** @param lostPoints the knowledge points whose evidence the report took back, trap points included */
    public void apply(UUID userId, ReportedResult reported, Set<UUID> lostPoints) {
        switch (reported) {
            case ReportedResult.Writing writing -> {
                WritingSubmission essay = writing.submission();
                reviews.cancelOptionalCriterionReviewsFrom(userId, essay.id());
                cancelErrorPatternReviews(userId, essay.practiceAttemptId(), lostPoints);
                releasePracticeReviews(userId, essay);
            }
            // A recorded answer is judged on mastery only: it never makes a Practice review, so there is nothing to release.
            case ReportedResult.Speaking spoken -> {
                reviews.cancelOptionalCriterionReviewsFrom(userId, spoken.submission().id());
                cancelErrorPatternReviews(userId, spoken.submission().practiceAttemptId(), lostPoints);
            }
            case ReportedResult.AssessmentEssay ignored -> { }
            case ReportedResult.PlacementSpeaking ignored -> { }
        }
    }

    /** The review of a parent point was raised because its trap point gathered evidence; that evidence is gone. */
    private void cancelErrorPatternReviews(UUID userId, UUID attemptId, Set<UUID> lostPoints) {
        if (attemptId == null || lostPoints.isEmpty()) return;
        Map<UUID, UUID> parentByTrap = traps.load().parentByTrapKp();
        Set<UUID> parents = lostPoints.stream().map(parentByTrap::get).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        if (!parents.isEmpty()) reviews.cancelOptionalErrorPatternReviewsFrom(userId, attemptId, parents);
    }

    private void releasePracticeReviews(UUID userId, WritingSubmission essay) {
        UUID attemptId = essay.practiceAttemptId();
        if (attemptId == null) return;
        UUID submitRequest = attempts.findOwned(userId, attemptId).map(PracticeAttempt::requestId).orElse(null);
        if (submitRequest == null) return;
        List<PracticeAnswer> answers = events.practiceAnswersOf(userId, submitRequest);
        UUID question = essay.prompt().questionVersionId();
        PracticeAnswer reported = answers.stream().filter(answer -> answer.questionVersionId().equals(question))
                .findFirst().orElse(null);
        // An essay that passed took nothing away from its points, so no review can come from it.
        if (reported == null || !Boolean.FALSE.equals(reported.correct())) return;
        Set<UUID> points = new HashSet<>(reported.knowledgePointIds());
        for (PracticeAnswer other : answers) {
            if (other != reported && Boolean.FALSE.equals(other.correct())) points.removeAll(other.knowledgePointIds());
        }
        reviews.releaseBlockingPracticeReviews(userId, attemptId, points);
    }
}
