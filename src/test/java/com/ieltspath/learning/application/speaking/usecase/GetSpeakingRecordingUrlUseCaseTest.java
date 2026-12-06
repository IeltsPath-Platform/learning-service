package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.learning.application.speaking.service.SpeakingSettingsFixture;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import com.ieltspath.learning.domain.speaking.vo.SpeakingScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GetSpeakingRecordingUrlUseCaseTest {
    private static final Instant NOW = Instant.parse("2026-12-02T09:00:00Z");

    private final SpeakingSubmissionRepository submissions = mock(SpeakingSubmissionRepository.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final GetSpeakingRecordingUrlUseCase useCase =
            new GetSpeakingRecordingUrlUseCase(submissions, storage, SpeakingSettingsFixture.enabled());
    private final UUID user = UUID.randomUUID();
    private final UUID uploaded = UUID.randomUUID();
    private final UUID missing = UUID.randomUUID();
    private SpeakingSubmission submission;

    @BeforeEach
    void setUp() {
        submission = SpeakingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(), SpeakingScope.PART, 0, NOW,
                List.of(SpeakingRecording.expected(uploaded, UUID.randomUUID(), 1, 1, "Do you work or study?"),
                        SpeakingRecording.expected(missing, UUID.randomUUID(), 1, 2, "Why?")), NOW);
        submission.attachRecording(uploaded, 1, "practice/" + user + "/2026-12-02_x/part1_q01.wav", "audio/wav", 32000, 5000, NOW);
        when(submissions.findOwned(submission.id(), user)).thenReturn(Optional.of(submission));
    }

    @Test
    void givesTheOwnerAShortLivedAddressForAStoredRecording() {
        when(storage.signedDownloadUrl(any(), any(), any(Duration.class))).thenReturn("https://signed.example/a");

        var result = useCase.execute(user, submission.id(), uploaded);

        assertEquals("https://signed.example/a", result.url());
        assertEquals(900, result.expiresInSeconds());
        verify(storage).signedDownloadUrl(SpeakingSettingsFixture.enabled().bucket(),
                "practice/" + user + "/2026-12-02_x/part1_q01.wav", Duration.ofMinutes(15));
    }

    @Test
    void anotherLearnerGetsNothing() {
        UUID other = UUID.randomUUID();
        when(submissions.findOwned(submission.id(), other)).thenReturn(Optional.empty());

        LearningRequestException refused = assertThrows(LearningRequestException.class,
                () -> useCase.execute(other, submission.id(), uploaded));

        assertEquals(404, refused.getStatus());
        verify(storage, never()).signedDownloadUrl(any(), any(), any());
    }

    @Test
    void aQuestionWithoutARecordingOrOutsideTheSubmissionGetsNothing() {
        assertEquals(404, assertThrows(LearningRequestException.class, () -> useCase.execute(user, submission.id(), missing)).getStatus());
        assertEquals(404, assertThrows(LearningRequestException.class,
                () -> useCase.execute(user, submission.id(), UUID.randomUUID())).getStatus());
        verify(storage, never()).signedDownloadUrl(any(), any(), any());
    }

    @Test
    void aKeyOutsideTheLearnersOwnFolderIsNeverSigned() {
        SpeakingSubmission stray = SpeakingSubmission.start(UUID.randomUUID(), user, UUID.randomUUID(), UUID.randomUUID(), SpeakingScope.PART, 0,
                NOW, List.of(SpeakingRecording.expected(uploaded, UUID.randomUUID(), 1, 1)), NOW);
        stray.attachRecording(uploaded, 1, "practice/" + UUID.randomUUID() + "/other.wav", "audio/wav", 32000, 5000, NOW);
        when(submissions.findOwned(stray.id(), user)).thenReturn(Optional.of(stray));

        assertEquals(404, assertThrows(LearningRequestException.class, () -> useCase.execute(user, stray.id(), uploaded)).getStatus());
        verify(storage, never()).signedDownloadUrl(any(), any(), any());
    }
}
