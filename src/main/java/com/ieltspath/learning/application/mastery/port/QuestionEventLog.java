package com.ieltspath.learning.application.mastery.port;

import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Per-question event log. Written in the same transaction as the submission it describes. A row already stored for the
 * same source reference and question is kept, so a replayed submission adds nothing.
 */
public interface QuestionEventLog {
    /**
     * Stores the events and returns, in order, the ones that are new: a row already stored for the same source reference
     * and question counts as no event. Reaching the learner's streak, quests and anomaly checks is the caller's job
     * (see {@code QuestionEvents}).
     */
    List<QuestionAttemptEvent> append(List<QuestionAttemptEvent> events);

    /** Removes the assessment events of one attempt, before a regraded result writes its own. */
    void removeAssessmentEvents(UUID userId, UUID attemptId);

    /** Questions already present before a pending assessment receives its remaining grades. */
    java.util.Set<UUID> assessmentQuestions(UUID userId, UUID attemptId);

    /**
     * The answers one Practice attempt was submitted with (events of the submit request), one per question, each with the
     * knowledge points the question tests and whether it was answered right ({@code null} when it was not judged).
     */
    List<PracticeAnswer> practiceAnswersOf(UUID userId, UUID submitRequestId);

    record PracticeAnswer(UUID questionVersionId, List<UUID> knowledgePointIds, Boolean correct) {
        public PracticeAnswer {
            knowledgePointIds = List.copyOf(knowledgePointIds);
        }
    }

    /**
     * Time and error statistics per knowledge point from the events since {@code since}. A point without events is
     * absent. The median ignores events without a reported duration.
     */
    Map<UUID, EventStats> statsByKnowledgePoint(UUID userId, Collection<UUID> knowledgePointIds, Instant since);

    /** The latest {@code perPoint} events of each point, newest first. */
    Map<UUID, List<RecentEvent>> recentByKnowledgePoint(UUID userId, Collection<UUID> knowledgePointIds, int perPoint);

    /**
     * Every error code the learner has recorded, with how many answers carried it and when it last did, over all sources
     * except {@code excludedSource}. Repeated attempts count: a mistake made again is what makes it recurring.
     */
    List<ErrorOccurrence> errorOccurrences(UUID userId, QuestionEventSource excludedSource);

    record ErrorOccurrence(String code, int count, Instant lastAt) {}

    /** {@code errors} are the most frequent error codes first, at most three. */
    record EventStats(Long medianDurationMs, List<ErrorCount> errors) {
        public EventStats {
            errors = List.copyOf(errors);
        }
    }

    record ErrorCount(String code, int count) {}

    /**
     * {@code revisionNo} and {@code revisionDelta} are set only for an essay event: the version number of the essay (1 for
     * the first) and its overall band minus the band of the version it revised (null for a first essay).
     */
    record RecentEvent(UUID questionVersionId, Boolean correct, Long durationMs, QuestionEventSource source,
                       String errorCode, Instant at, Integer revisionNo, java.math.BigDecimal revisionDelta) {
        public RecentEvent(UUID questionVersionId, Boolean correct, Long durationMs, QuestionEventSource source,
                           String errorCode, Instant at) {
            this(questionVersionId, correct, durationMs, source, errorCode, at, null, null);
        }
    }
}
