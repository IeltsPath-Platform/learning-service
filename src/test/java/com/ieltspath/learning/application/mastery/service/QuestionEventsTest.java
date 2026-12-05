package com.ieltspath.learning.application.mastery.service;

import com.ieltspath.learning.application.mastery.port.QuestionEventLog;
import com.ieltspath.learning.domain.mastery.vo.QuestionAttemptEvent;
import com.ieltspath.learning.domain.mastery.vo.QuestionEventSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QuestionEventsTest {
    private final QuestionEventLog log = mock(QuestionEventLog.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final QuestionEvents events = new QuestionEvents(log, publisher);

    private static QuestionAttemptEvent event(UUID user, UUID request) {
        return QuestionAttemptEvent.of(user, UUID.randomUUID(), List.of(UUID.randomUUID()), true, 4000L, null,
                QuestionEventSource.PRACTICE_SET, request, true);
    }

    @Test
    void aFirstSubmissionPublishesTheAnswersItAdded() {
        UUID user = UUID.randomUUID();
        var first = event(user, UUID.randomUUID());
        var second = event(user, first.sourceReferenceId());
        when(log.append(List.of(first, second))).thenReturn(List.of(first, second));

        events.record(List.of(first, second));

        var published = ArgumentCaptor.forClass(QuestionEventsAppended.class);
        verify(publisher).publishEvent(published.capture());
        assertEquals(user, published.getValue().userId());
        assertEquals(List.of(first, second), published.getValue().events());
    }

    @Test
    void aRepeatedSubmissionStillTellsTheListenersWhoAnsweredButAddsNoAnswer() {
        UUID user = UUID.randomUUID();
        var replayed = event(user, UUID.randomUUID());
        when(log.append(List.of(replayed))).thenReturn(List.of());

        events.record(List.of(replayed));

        var published = ArgumentCaptor.forClass(QuestionEventsAppended.class);
        verify(publisher).publishEvent(published.capture());
        assertTrue(published.getValue().events().isEmpty(), "nothing new, so nothing is counted twice");
    }

    @Test
    void eachLearnerGetsTheirOwnEvent() {
        UUID one = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var mine = event(one, UUID.randomUUID());
        var theirs = event(other, UUID.randomUUID());
        when(log.append(List.of(mine, theirs))).thenReturn(List.of(mine, theirs));

        events.record(List.of(mine, theirs));

        var published = ArgumentCaptor.forClass(QuestionEventsAppended.class);
        verify(publisher, times(2)).publishEvent(published.capture());
        assertEquals(List.of(mine), published.getAllValues().stream().filter(e -> e.userId().equals(one))
                .findFirst().orElseThrow().events());
        assertEquals(List.of(theirs), published.getAllValues().stream().filter(e -> e.userId().equals(other))
                .findFirst().orElseThrow().events());
    }

    @Test
    void noEventsMeansNothingIsStoredOrPublished() {
        events.record(List.of());

        verify(log, never()).append(any());
        verify(publisher, never()).publishEvent(any(Object.class));
    }
}
