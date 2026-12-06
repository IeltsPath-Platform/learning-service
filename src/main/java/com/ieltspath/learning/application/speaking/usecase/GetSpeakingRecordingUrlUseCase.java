package com.ieltspath.learning.application.speaking.usecase;

import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.learning.application.shared.exception.LearningRequestException;
import com.ieltspath.learning.application.speaking.service.SpeakingPracticeSettings;
import com.ieltspath.learning.application.speaking.service.SpeakingRecordingKeys;
import com.ieltspath.learning.domain.speaking.aggregate.SpeakingSubmission;
import com.ieltspath.learning.domain.speaking.repository.SpeakingSubmissionRepository;
import com.ieltspath.learning.domain.speaking.vo.SpeakingRecording;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

/**
 * A short-lived address for the learner to listen again to one of their own recordings. Only the owner of the submission gets
 * it, only for a recording that was stored, and the key must be inside the learner's own folder before it is signed. The address
 * is neither stored nor logged.
 */
@Service
public class GetSpeakingRecordingUrlUseCase {
    /** Long enough to listen to an answer; the page asks again when the player cannot load it any more. */
    static final Duration URL_TTL = Duration.ofMinutes(15);

    private final SpeakingSubmissionRepository submissions;
    private final ObjectStorage storage;
    private final SpeakingPracticeSettings settings;

    public GetSpeakingRecordingUrlUseCase(SpeakingSubmissionRepository submissions, @Lazy ObjectStorage storage,
                                          SpeakingPracticeSettings settings) {
        this.submissions = submissions;
        this.storage = storage;
        this.settings = settings;
    }

    public RecordingUrl execute(UUID userId, UUID submissionId, UUID questionVersionId) {
        SpeakingSubmission submission = submissions.findOwned(submissionId, userId).orElseThrow(GetSpeakingRecordingUrlUseCase::notFound);
        SpeakingRecording recording = submission.recordingFor(questionVersionId).filter(SpeakingRecording::isUploaded)
                .orElseThrow(GetSpeakingRecordingUrlUseCase::notFound);
        if (!SpeakingRecordingKeys.isOwnedBy(recording.objectKey(), userId)) throw notFound();
        return new RecordingUrl(storage.signedDownloadUrl(settings.bucket(), recording.objectKey(), URL_TTL), (int) URL_TTL.toSeconds());
    }

    private static LearningRequestException notFound() {
        return new LearningRequestException(404, "SPEAKING_RECORDING_NOT_FOUND", "Không tìm thấy bản ghi âm của bài nói này.");
    }

    public record RecordingUrl(String url, int expiresInSeconds) { }
}
