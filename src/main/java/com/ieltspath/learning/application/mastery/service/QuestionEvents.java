package com.ieltspath.learning.application.mastery.service;

import com.ieltspath.learning.application.mastery.port.QuestionEventLog;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * The one place that writes learners' answers to the event log. After the rows are stored it tells the rest of the
 * application which learners have new answers ({@link QuestionEventsAppended}): their open flags are closed, and streak,
 * daily quests and the anomaly check run from it. The event carries only the answers that were new, so a repeated
 * submission adds nothing. Call it inside the transaction of the submission it describes.
 */
@Component
public class QuestionEvents {
    private final QuestionEventLog log;
    private final ApplicationEventPublisher publisher;

    public QuestionEvents(QuestionEventLog log, ApplicationEventPublisher publisher) {
        this.log = log;
        this.publisher = publisher;
    }

    public void record(List<QuestionAttemptEvent> events) {
        if (events.isEmpty()) return;
        List<QuestionAttemptEvent> fresh = log.append(events);
        events.stream().map(QuestionAttemptEvent::userId).distinct().forEach(user -> publisher.publishEvent(
                new QuestionEventsAppended(user, fresh.stream().filter(event -> event.userId().equals(user)).toList())));
    }

    /** Removes the assessment events of one attempt, before a regraded result writes its own. */
    public void removeAssessmentEvents(UUID userId, UUID attemptId) {
        log.removeAssessmentEvents(userId, attemptId);
    }

    public java.util.Set<UUID> assessmentQuestions(UUID userId, UUID attemptId) {
        return log.assessmentQuestions(userId, attemptId);
    }
}
