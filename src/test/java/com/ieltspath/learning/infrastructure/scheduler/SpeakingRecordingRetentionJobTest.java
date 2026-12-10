package com.ieltspath.learning.infrastructure.scheduler;

import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.learning.application.speaking.service.SpeakingSettingsFixture;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpeakingRecordingRetentionJobTest {
    private static final Instant NOW = Instant.parse("2026-11-04T05:00:00Z");

    private final SpeakingSubmissionRepository submissions = mock(SpeakingSubmissionRepository.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final SpeakingRecordingRetentionJob job = new SpeakingRecordingRetentionJob(submissions, storage,
            SpeakingSettingsFixture.enabled());

    private static List<SpeakingSubmission> expired(int count) {
        List<SpeakingSubmission> list = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            list.add(SpeakingSubmission.start(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    SpeakingScope.PART, 5, NOW, List.of(SpeakingRecording.expected(UUID.randomUUID(), UUID.randomUUID(), 1, 1)), NOW));
        }
        return list;
    }

    @Test
    void aRunKeepsGoingUntilNothingExpiredIsLeft() {
        when(submissions.findExpiredBefore(any(), anyInt())).thenReturn(expired(100), expired(100), expired(30), List.of());
        when(submissions.preparePurge(any(), any())).thenReturn(true);

        job.purgeBatch();

        verify(submissions, times(230)).preparePurge(any(), any());
    }

    @Test
    void aRunStopsWhenNoRowCouldBePurged() {
        when(submissions.findExpiredBefore(any(), anyInt())).thenReturn(expired(3));
        when(submissions.preparePurge(any(), any())).thenReturn(false);

        job.purgeBatch();

        // One read, not fifty: the same stuck rows would come back every time.
        verify(submissions, times(1)).findExpiredBefore(any(), anyInt());
    }

    @Test
    void aBrokenRowDoesNotBlockLaterRowsOrKeepTheRunAlive() {
        var rows = expired(2);
        var broken = rows.getFirst().id();
        var healthy = rows.getLast().id();
        when(submissions.findExpiredBefore(any(), anyInt())).thenReturn(rows, List.of(rows.getFirst()));
        when(submissions.preparePurge(org.mockito.ArgumentMatchers.eq(broken), any()))
                .thenThrow(new IllegalStateException("invalid row"));
        when(submissions.preparePurge(org.mockito.ArgumentMatchers.eq(healthy), any())).thenReturn(true);
        when(submissions.claimRecordingPurges(any(), anyInt())).thenReturn(List.of(), List.of(
                new SpeakingSubmissionRepository.RecordingPurge(healthy, List.of("speaking/healthy.webm"))), List.of());

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), job::purgeBatch);

        verify(submissions).preparePurge(org.mockito.ArgumentMatchers.eq(healthy), any());
        verify(storage).delete(any(), org.mockito.ArgumentMatchers.eq("speaking/healthy.webm"));
        verify(submissions).finishRecordingPurge(healthy);
        verify(submissions, times(2)).findExpiredBefore(any(), anyInt());
        verify(submissions, times(2)).preparePurge(org.mockito.ArgumentMatchers.eq(broken), any());
    }

    @Test
    void storageFailureKeepsTheDurablePurgeForRetry() {
        var id = UUID.randomUUID();
        when(submissions.claimRecordingPurges(any(), anyInt())).thenReturn(List.of(
                new SpeakingSubmissionRepository.RecordingPurge(id, List.of("speaking/expired.webm"))));
        org.mockito.Mockito.doThrow(new IllegalStateException("storage unavailable"))
                .when(storage).delete(any(), any());

        job.purgeBatch();

        verify(storage).delete(any(), org.mockito.ArgumentMatchers.eq("speaking/expired.webm"));
        verify(submissions, org.mockito.Mockito.never()).finishRecordingPurge(any());
    }

    @Test
    void aBacklogIsDrainedEvenWhenNoMoreSubmissionsExpire() {
        var pending = java.util.stream.IntStream.range(0, 100).mapToObj(i ->
                new SpeakingSubmissionRepository.RecordingPurge(UUID.randomUUID(), List.of("speaking/" + i))).toList();
        when(submissions.claimRecordingPurges(any(), anyInt())).thenReturn(pending,
                List.of(new SpeakingSubmissionRepository.RecordingPurge(UUID.randomUUID(), List.of("speaking/last"))));

        job.purgeBatch();

        verify(submissions, times(101)).finishRecordingPurge(any());
        verify(storage, times(101)).delete(any(), any());
    }
}
