package com.ieltspath.learning.domain.writing.service;

import com.ieltspath.learning.domain.writing.vo.WritingGrade;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * Finds, in the grade of a learner's essay, the sentence that made a knowledge point fail, so the reminder of a Writing
 * review can show the learner their own words. The grade is searched for a FAIL judgment of the point (checklist item
 * first, then the question point judgments, then the criterion sub judgments) and then for an error the grade marked
 * against the point. Only a judgment that quotes the essay counts: a band, or a judgment without an excerpt, gives
 * nothing to show.
 */
public final class WritingFailureQuote {

    /** {@code excerpt} is an exact part of the learner's essay; {@code reason} and {@code fix} may be null. */
    public record Quote(String excerpt, String reason, String fix) {
        public Quote {
            if (excerpt == null || excerpt.isBlank()) throw new IllegalArgumentException("excerpt is required");
        }
    }

    public Optional<Quote> find(WritingGrade grade, Collection<UUID> points) {
        if (grade == null || points == null || points.isEmpty()) return Optional.empty();
        for (WritingGrade.ChecklistJudgment item : grade.checklist()) {
            if (item.required() && item.judgment() == WritingGrade.Judgment.FAIL && item.knowledgePointId() != null
                    && points.contains(item.knowledgePointId()) && quotes(item.excerpt())) {
                return Optional.of(new Quote(item.excerpt(), blankToNull(item.reason()), blankToNull(item.fix())));
            }
        }
        for (WritingGrade.KnowledgeJudgment judgment : grade.taskKnowledgePointJudgments()) {
            Optional<Quote> found = fromJudgment(judgment, points);
            if (found.isPresent()) return found;
        }
        if (grade.criteria() != null) {
            for (WritingGrade.Criterion criterion : grade.criteria()) {
                if (criterion == null || criterion.knowledgePointJudgments() == null) continue;
                for (WritingGrade.KnowledgeJudgment judgment : criterion.knowledgePointJudgments()) {
                    Optional<Quote> found = fromJudgment(judgment, points);
                    if (found.isPresent()) return found;
                }
            }
        }
        if (grade.corrections() != null) {
            for (WritingGrade.Correction correction : grade.corrections()) {
                if (correction == null || correction.suggestionOnly() || correction.practiceKnowledgePointId() == null
                        || !points.contains(correction.practiceKnowledgePointId()) || !quotes(correction.excerpt())) continue;
                String reason = blankToNull(correction.reason());
                return Optional.of(new Quote(correction.excerpt(),
                        reason != null ? reason : blankToNull(correction.fixHint()), blankToNull(correction.suggestion())));
            }
        }
        return Optional.empty();
    }

    private static Optional<Quote> fromJudgment(WritingGrade.KnowledgeJudgment judgment, Collection<UUID> points) {
        if (judgment == null || judgment.judgment() != WritingGrade.Judgment.FAIL
                || !points.contains(judgment.knowledgePointId()) || !quotes(judgment.excerpt())) return Optional.empty();
        return Optional.of(new Quote(judgment.excerpt(), blankToNull(judgment.reason()), null));
    }

    private static boolean quotes(String excerpt) {
        return excerpt != null && !excerpt.isBlank();
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
